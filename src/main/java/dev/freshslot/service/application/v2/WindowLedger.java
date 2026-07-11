package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.store.WindowId;
import dev.freshslot.service.persistence.v2.V2WindowCapacityRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The per-window booking-cap ledger for DRONE_DELIVERY / RX_DELIVERY /
 * ON_DEMAND — the v2 sibling of the frozen {@code CapacityLedger}, same
 * two-phase discipline: {@link #prepare} creates the row in its own short
 * transaction BEFORE the booking transaction opens; {@link #consume} is the
 * G5 conditional atomic update inside it. AUTO_CARE never has rows here
 * (C = P — the bay pool alone constrains, R-11c) and the v1 pair consumes
 * {@code slot_capacity} through the untouched CapacityLedger (R-7i).
 */
@Component
public class WindowLedger {

    private final V2WindowCapacityRepository repository;
    private final RowCreator rowCreator;

    public WindowLedger(V2WindowCapacityRepository repository, RowCreator rowCreator) {
        this.repository = repository;
        this.rowCreator = rowCreator;
    }

    /** Ensure the window's cap row exists. Call BEFORE the booking transaction opens. */
    public void prepare(WindowId windowId, int capacity) {
        if (repository.existsById(windowId.value())) {
            return;
        }
        try {
            rowCreator.createIfMissing(windowId, capacity);
        } catch (DataAccessException lostCreationRace) {
            // A concurrent first booking created the row; it exists now.
        }
    }

    /**
     * Consume one unit inside the caller's transaction.
     *
     * @throws DomainException SLOT_FULL when the window has no headroom left
     */
    public void consume(String windowId) {
        if (repository.tryConsume(windowId) == 0) {
            throw DomainException.slotFull(windowId);
        }
    }

    /** G6: releases one unit, guarded so booked can never go negative. */
    public void release(String windowId) {
        repository.release(windowId);
    }

    @Component
    public static class RowCreator {

        private final V2WindowCapacityRepository repository;

        public RowCreator(V2WindowCapacityRepository repository) {
            this.repository = repository;
        }

        /** Own transaction: a lost duplicate-key race rolls back only this insert. */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void createIfMissing(WindowId windowId, int capacity) {
            repository.ensureRow(windowId.value(), windowId.storeId(), windowId.date(),
                    windowId.serviceType().name(), capacity);
        }
    }
}
