package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.persistence.v2.RxActiveControlledRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The controlled-substance allowance of PRD 9 R-9d as a capacity-1 counter:
 * at most one CONFIRMED-or-held controlled RX order per customer, across all
 * stores. Acquire is the G7 MERGE-when-absent, transfer the guarded holder
 * update (hold → reservation on confirm, a later work package), release the
 * G8 guarded DELETE — all rowcount-verdict conditional statements executed
 * inside the caller's booking transaction, never read-modify-write.
 */
@Component
public class RxLimitLedger {

    /** Holder kinds; HOLD arrives with PRD 12. */
    public static final String RESERVATION = "RESERVATION";
    public static final String HOLD = "HOLD";

    private static final Logger log = LoggerFactory.getLogger(RxLimitLedger.class);

    private final RxActiveControlledRepository repository;

    public RxLimitLedger(RxActiveControlledRepository repository) {
        this.repository = repository;
    }

    /**
     * G7 — acquire the allowance inside the caller's transaction.
     *
     * @throws DomainException RX_LIMIT when the customer already holds one
     */
    public void claim(String customerId, String holderKind, String holderId) {
        if (repository.tryClaim(customerId, holderKind, holderId) == 0) {
            throw DomainException.rxLimit(customerId);
        }
    }

    /** Guarded holder move; rowcount 0 means the allowance was not this holder's. */
    public void transfer(String customerId, String fromHolderId, String toHolderKind, String toHolderId) {
        if (repository.transfer(customerId, fromHolderId, toHolderKind, toHolderId) == 0) {
            log.warn("Controlled-allowance transfer found no row for customer {} holder {}",
                    customerId, fromHolderId);
        }
    }

    /** G8 — release exactly once; a repeat (guarded on the holder) frees nothing. */
    public void release(String customerId, String holderId) {
        repository.releaseHolder(customerId, holderId);
    }

    /**
     * The pure stage-9 read: whether the allowance is currently held. The G7
     * claim remains the authority under races — this read only lets the gate
     * answer RX_LIMIT at its R-7a position, ahead of the pool and capacity
     * guards (DR-3).
     */
    public boolean isHeld(String customerId) {
        return repository.existsById(customerId);
    }
}
