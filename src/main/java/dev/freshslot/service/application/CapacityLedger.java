package dev.freshslot.service.application;

import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.persistence.SlotCapacityRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The per-slot capacity ledger, safe under concurrency.
 *
 * <p>Two-phase by design. {@link #prepare} lazily creates the ledger row in its
 * own short transaction and MUST be called before the caller opens its booking
 * transaction — never from inside one, or two pooled connections would be held
 * at once and a loaded pool deadlocks against itself. {@link #consume} is then a
 * single conditional atomic update inside the caller's transaction: the database
 * serializes writers on the row, so the {@code reserved < capacity} guard can
 * never be overtaken and overbooking is impossible.
 */
@Component
public class CapacityLedger {

    private final SlotCapacityRepository repository;
    private final RowCreator rowCreator;

    public CapacityLedger(SlotCapacityRepository repository, RowCreator rowCreator) {
        this.repository = repository;
        this.rowCreator = rowCreator;
    }

    /** Ensure the ledger row exists. Call BEFORE the booking transaction opens. */
    public void prepare(SlotId slot, int capacity) {
        if (repository.existsById(slot.value())) {
            return;
        }
        try {
            rowCreator.createIfMissing(slot.value(), capacity);
        } catch (DataAccessException lostCreationRace) {
            // A concurrent first booking created the row; it exists now.
        }
    }

    /**
     * Consume one unit inside the caller's transaction.
     *
     * @throws DomainException SLOT_FULL when the slot has no headroom left
     */
    public void consume(SlotId slot) {
        if (repository.tryConsume(slot.value()) == 0) {
            throw DomainException.slotFull(slot.value());
        }
    }

    public void release(String slotId) {
        repository.release(slotId);
    }

    @Component
    public static class RowCreator {

        private final SlotCapacityRepository repository;

        public RowCreator(SlotCapacityRepository repository) {
            this.repository = repository;
        }

        /** Own transaction: a lost duplicate-key race rolls back only this insert. */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void createIfMissing(String slotId, int capacity) {
            repository.ensureRow(slotId, capacity);
        }
    }
}
