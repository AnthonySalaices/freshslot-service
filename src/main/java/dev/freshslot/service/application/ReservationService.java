package dev.freshslot.service.application;

import dev.freshslot.service.domain.BookingRules;
import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.SlotCatalog;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.persistence.ReservationEntity;
import dev.freshslot.service.persistence.ReservationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;

/**
 * Reservation lifecycle: create, read, reschedule, cancel.
 *
 * <p>Rule precedence on every booking-shaped operation is the contract's:
 * existence → blackout → horizon → cutoff → capacity. Capacity is consumed via
 * the {@link CapacityLedger}'s conditional atomic update, so two racing bookings
 * of the last unit cannot both succeed.
 *
 * <p>Transaction shape: ledger-row preparation runs BEFORE the booking
 * transaction (see {@link CapacityLedger#prepare}); the booking transaction
 * itself (via {@link TransactionTemplate}) then holds exactly one connection and
 * is all-or-nothing — a reschedule that fails for any reason rolls back to
 * exactly the pre-call state, so the original reservation is never orphaned.
 */
@Service
public class ReservationService {

    private final BookingRules rules;
    private final SlotCatalog catalog;
    private final ReservationRepository reservations;
    private final CapacityLedger capacityLedger;
    private final TransactionTemplate bookingTx;

    public ReservationService(BookingRules rules, SlotCatalog catalog,
                              ReservationRepository reservations,
                              CapacityLedger capacityLedger,
                              PlatformTransactionManager transactionManager) {
        this.rules = rules;
        this.catalog = catalog;
        this.reservations = reservations;
        this.capacityLedger = capacityLedger;
        this.bookingTx = new TransactionTemplate(transactionManager);
    }

    public ReservationEntity reserve(String rawSlotId, String customerId, String rawTier, Instant now) {
        if (rawSlotId == null || rawSlotId.isBlank()) {
            throw DomainException.validation("Body field 'slotId' is required");
        }
        if (customerId == null || customerId.isBlank()) {
            throw DomainException.validation("Body field 'customerId' is required");
        }
        CustomerTier tier = CustomerTier.parse(rawTier)
                .orElseThrow(() -> DomainException.validation(
                        "Body field 'customerTier' must be STANDARD or PREMIUM"));

        SlotId slot = catalog.resolve(rawSlotId);
        capacityLedger.prepare(slot, catalog.capacityOf(slot));

        return bookingTx.execute(status -> {
            rules.checkBookable(slot, tier, now);
            capacityLedger.consume(slot);
            return reservations.save(new ReservationEntity(
                    "res-" + UUID.randomUUID(), slot.value(), customerId, tier, now));
        });
    }

    @Transactional(readOnly = true)
    public ReservationEntity get(String reservationId) {
        return reservations.findById(reservationId)
                .orElseThrow(() -> DomainException.reservationNotFound(reservationId));
    }

    public ReservationEntity reschedule(String reservationId, String rawNewSlotId, Instant now) {
        // Ledger-row preparation for the target, outside the transaction. Creating
        // a (reserved=0) row for a slot the validation chain later rejects is
        // harmless and unobservable; all rule checks happen transactionally below.
        if (rawNewSlotId != null && !rawNewSlotId.isBlank()) {
            try {
                SlotId target = catalog.resolve(rawNewSlotId);
                capacityLedger.prepare(target, catalog.capacityOf(target));
            } catch (DomainException notASlot) {
                // Invalid target — the transactional validation below rejects it
                // with the proper error and precedence.
            }
        }

        return bookingTx.execute(status -> {
            ReservationEntity reservation = reservations.findById(reservationId)
                    .orElseThrow(() -> DomainException.reservationNotFound(reservationId));
            if (!reservation.isConfirmed()) {
                throw DomainException.reservationCancelled(reservationId);
            }
            if (rawNewSlotId == null || rawNewSlotId.isBlank()) {
                throw DomainException.validation("Body field 'newSlotId' is required");
            }
            if (rawNewSlotId.equals(reservation.slotId())) {
                return reservation; // idempotent no-op
            }

            // Validate the target under ALL booking rules, with the RESERVATION's
            // tier, before any state moves. Any throw rolls the transaction back.
            SlotId target = catalog.resolve(rawNewSlotId);
            rules.checkBookable(target, reservation.customerTier(), now);
            capacityLedger.consume(target);
            capacityLedger.release(reservation.slotId());

            reservation.moveTo(target.value(), now);
            return reservation;
        });
    }

    /** Idempotent: cancelling twice releases capacity exactly once. */
    @Transactional
    public void cancel(String reservationId) {
        ReservationEntity reservation = get(reservationId);
        if (!reservation.isConfirmed()) {
            return;
        }
        reservation.cancel();
        capacityLedger.release(reservation.slotId());
    }
}
