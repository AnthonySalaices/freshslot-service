package dev.freshslot.service.application.v2;

import dev.freshslot.service.cache.V2CacheInvalidator;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.v2.StoreDateMetaRepository;
import dev.freshslot.service.time.RequestClock;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;

/**
 * The real {@link MutationTracker} (TECH-SPEC §8.3): fills the WP2/WP3 seam
 * with, per counted mutation and inside the caller's transaction,
 *
 * <ol>
 *   <li>the G15 increment on {@code store_date_meta} — deliberately the LAST
 *       lock in the §5.3 canonical order, so concurrent mutations of one
 *       (store, date) serialize their tails on the least-contended row;</li>
 *   <li>the G15 threshold claim — a conditional atomic update whose rowcount
 *       elects EXACTLY ONE transaction per crossing of 25 to build the
 *       MUTATION_THRESHOLD snapshot right there, same connection, state
 *       consistent with the mutation it rode in on (AC-15.2, R-7g);</li>
 *   <li>a post-commit {@link TransactionSynchronization} that runs the R-16d
 *       availability eviction for the (store, date, type) scope — after the
 *       commit, before the caller's success response is written, which is
 *       what makes read-your-writes (R-16e bound 1) unconditional.</li>
 * </ol>
 *
 * <p>The counter row is created lazily: the increment-retry-after-MERGE
 * fallback below runs in the caller's transaction rather than a prepare
 * phase because the WP2/WP3 call sites (sweeper expiry included) predate this
 * bean. That is safe HERE and only here — the row is the last lock in the
 * canonical order and the MERGE holds no second connection; see the
 * repository javadoc.
 */
@Component
public class DatabaseMutationTracker implements MutationTracker {

    private final StoreDateMetaRepository meta;
    private final SnapshotService snapshots;
    private final V2CacheInvalidator invalidator;
    private final V2Policy v2Policy;
    private final RequestClock clock;

    public DatabaseMutationTracker(StoreDateMetaRepository meta, @Lazy SnapshotService snapshots,
                                   V2CacheInvalidator invalidator, V2Policy v2Policy,
                                   RequestClock clock) {
        this.meta = meta;
        // @Lazy breaks the wiring cycle tracker → snapshots → waitlist →
        // tracker; the proxy resolves on the first threshold crossing.
        this.snapshots = snapshots;
        this.invalidator = invalidator;
        this.v2Policy = v2Policy;
        this.clock = clock;
    }

    @Override
    public void count(String storeId, LocalDate date, V2ServiceType serviceType) {
        increment(storeId, date);
        if (meta.claimThreshold(storeId, date, v2Policy.snapshotMutationThreshold()) == 1) {
            // This transaction IS the 25th counted mutation: build the
            // snapshot at the seq the claim just allocated (§8.3). The scope
            // was swept at the mutation's own entry point (§5.4 step 1).
            snapshots.takeThresholdSnapshot(storeId, date, clock.now());
        }
        registerPostCommitEviction(storeId, date, serviceType);
    }

    /** G15 first half, with the lazy first-mutation row creation described in the class javadoc. */
    private void increment(String storeId, LocalDate date) {
        if (meta.increment(storeId, date) == 1) {
            return;
        }
        try {
            meta.ensureRow(storeId, date);
        } catch (DataAccessException lostCreationRace) {
            // A concurrent first mutation created the row; it exists now.
        }
        if (meta.increment(storeId, date) == 0) {
            // Cannot happen once the row exists; fail loudly rather than lose a count.
            throw new IllegalStateException(
                    "store_date_meta row unreachable for " + storeId + " " + date);
        }
    }

    /** §10.4: eviction runs after successful commit, before the response — never on rollback. */
    private void registerPostCommitEviction(String storeId, LocalDate date, V2ServiceType serviceType) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidator.evictAvailability(storeId, date, serviceType);
                }
            });
        } else {
            // Defensive only: every counted mutation runs transactionally.
            invalidator.evictAvailability(storeId, date, serviceType);
        }
    }
}
