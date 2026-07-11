package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.pool.CommitmentPlan;
import dev.freshslot.service.domain.pool.CommitmentPlan.PoolHour;
import dev.freshslot.service.persistence.v2.PoolHourEntity;
import dev.freshslot.service.persistence.v2.PoolHourRepository;
import dev.freshslot.service.persistence.v2.ResourcePoolEntity;
import dev.freshslot.service.persistence.v2.ResourcePoolRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;
import java.util.SortedMap;

/**
 * The pool-hour ledger, safe under concurrency — the {@code CapacityLedger}
 * two-phase pattern generalized to multi-row commitments (TECH-SPEC §5.2–5.4).
 *
 * <p>{@link #prepare} lazily creates every row a delta map touches, each in
 * its own short transaction, and MUST run before the caller opens its booking
 * transaction — never from inside one, or two pooled connections are held at
 * once and a loaded pool deadlocks against itself. {@link #applyDelta} then
 * walks ONE merged map in ascending primary-key order inside the caller's
 * transaction: +1 via the G3 guard, −1 via the G4 guard. The single sorted
 * pass is the §5.3 canonical lock order — consume and release are never two
 * passes, which is what makes opposing reschedules deadlock-free — and any G3
 * rejection throws, so the caller's rollback restores every row already
 * moved: all-or-nothing is the transaction, not compensation logic.
 */
@Component
public class PoolLedger {

    private static final Logger log = LoggerFactory.getLogger(PoolLedger.class);

    private final PoolHourRepository repository;
    private final ResourcePoolRepository poolSizes;
    private final RowCreator rowCreator;

    public PoolLedger(PoolHourRepository repository, ResourcePoolRepository poolSizes,
                      RowCreator rowCreator) {
        this.repository = repository;
        this.poolSizes = poolSizes;
        this.rowCreator = rowCreator;
    }

    /** Ensure rows exist for one plan's hours. Call BEFORE the booking transaction opens. */
    public void prepare(CommitmentPlan plan) {
        prepare(plan.consumeDeltas().keySet());
    }

    /** Ensure rows exist for every hour a merged delta map touches. */
    public void prepare(Set<PoolHour> touched) {
        for (PoolHour poolHour : touched) {
            if (repository.existsById(new PoolHourEntity.Key(
                    poolHour.storeId(), poolHour.date(), poolHour.poolType().name(), poolHour.hour()))) {
                continue;
            }
            // Size is copied from resource_pools at row creation (§4.3); a
            // capability with no configured pool is a size-0 pool — every
            // window POOL_EXHAUSTED, never SERVICE_NOT_OFFERED (PRD 7 edge).
            int size = poolSizes.findById(new ResourcePoolEntity.Key(
                            poolHour.storeId(), poolHour.poolType().name()))
                    .map(ResourcePoolEntity::size)
                    .orElse(0);
            try {
                rowCreator.createIfMissing(poolHour, size);
            } catch (DataAccessException lostCreationRace) {
                // A concurrent first commitment created the row; it exists now.
            }
        }
    }

    /** Consume one plan (+1 every hour) inside the caller's transaction. */
    public void consume(CommitmentPlan plan) {
        applyDelta(plan.consumeDeltas());
    }

    /** Release one plan (−1 every hour) inside the caller's transaction. */
    public void releasePlan(CommitmentPlan plan) {
        applyDelta(plan.releaseDeltas());
    }

    /**
     * Apply one merged delta map inside the caller's transaction, strictly in
     * ascending PK order (the map is sorted by construction).
     *
     * @throws DomainException POOL_EXHAUSTED on the first G3 rejection — the
     *                         caller's transaction rolls back every prior row
     */
    public void applyDelta(SortedMap<PoolHour, Integer> deltas) {
        for (var entry : deltas.entrySet()) {
            PoolHour poolHour = entry.getKey();
            int delta = entry.getValue();
            // One plan moves one unit per hour, but a merged map can net more
            // (a reschedule's target and a §9 promotion sharing an hour, say):
            // each unit still goes through its own G3/G4 guard, and the row
            // stays locked after the first, so the loop is one acquisition.
            for (int unit = 0; unit < Math.abs(delta); unit++) {
                if (delta > 0) {
                    if (repository.tryCommit(poolHour.storeId(), poolHour.date(),
                            poolHour.poolType().name(), poolHour.hour()) == 0) {
                        throw DomainException.poolExhausted(
                                poolHour.poolType().name() + " at " + poolHour.storeId()
                                        + " on " + poolHour.date() + " hour " + poolHour.hour());
                    }
                } else {
                    if (repository.release(poolHour.storeId(), poolHour.date(),
                            poolHour.poolType().name(), poolHour.hour()) == 0) {
                        // Guarded no-op: must not happen — a release without a commitment.
                        log.warn("Pool release found nothing to release: {}", poolHour);
                    }
                }
            }
        }
    }

    @Component
    public static class RowCreator {

        private final PoolHourRepository repository;

        public RowCreator(PoolHourRepository repository) {
            this.repository = repository;
        }

        /** Own transaction: a lost duplicate-key race rolls back only this insert. */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void createIfMissing(PoolHour poolHour, int size) {
            repository.ensureRow(poolHour.storeId(), poolHour.date(),
                    poolHour.poolType().name(), poolHour.hour(), size);
        }
    }
}
