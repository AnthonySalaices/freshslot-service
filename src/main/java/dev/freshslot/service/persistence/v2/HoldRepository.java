package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The hold lifecycle as conditional atomic transitions (TECH-SPEC §5.1
 * G11/G12/G13, §5.5). Release side effects bind to the transition OUT of
 * ACTIVE, wherever it happens: the caller whose rowcount is 1 — and only that
 * caller — performs the counter releases (or, for confirm, the zero-movement
 * transfer). EXPIRED→CANCELLED and repeat transitions carry no release, which
 * is what makes AC-12.3's "frees nothing further" unconditional.
 */
public interface HoldRepository extends JpaRepository<HoldEntity, String> {

    /**
     * G11 — expire exactly once: rowcount 1 elects THIS caller to release the
     * hold's commitments (and run the §9 promotion attempt) in its own
     * transaction; 0 means another sweep already won. The strict
     * {@code expires_at < now} matches the inclusive confirm boundary from
     * the other side (AC-12.1).
     */
    @Modifying
    @Query("UPDATE HoldEntity h SET h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.EXPIRED "
            + "WHERE h.holdId = :holdId "
            + "AND h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.ACTIVE "
            + "AND h.expiresAt < :now")
    int markExpired(@Param("holdId") String holdId, @Param("now") Instant now);

    /**
     * G12 — confirm exactly once: runs after the service's inclusive
     * {@code now ≤ expiresAt} read check; the ACTIVE predicate keeps racing
     * confirms/cancels/sweeps to one winner. Rowcount 0 → answer per the
     * row's current status (409 HOLD_ALREADY_CONFIRMED / 410 HOLD_EXPIRED).
     */
    @Modifying
    @Query("UPDATE HoldEntity h SET h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.CONFIRMED, "
            + "h.reservationId = :reservationId "
            + "WHERE h.holdId = :holdId "
            + "AND h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.ACTIVE")
    int markConfirmed(@Param("holdId") String holdId, @Param("reservationId") String reservationId);

    /**
     * G13, releasing half — the ACTIVE→CANCELLED transition: rowcount 1
     * elects this DELETE to release. A lapsed-but-unswept hold never takes
     * this path (the service sweeps it to EXPIRED first, which released).
     */
    @Modifying
    @Query("UPDATE HoldEntity h SET h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.CANCELLED "
            + "WHERE h.holdId = :holdId "
            + "AND h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.ACTIVE")
    int markCancelledFromActive(@Param("holdId") String holdId);

    /**
     * G13, no-release half — EXPIRED→CANCELLED: the expiry already released,
     * so this transition only records the customer's DELETE (idempotent 204).
     */
    @Modifying
    @Query("UPDATE HoldEntity h SET h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.CANCELLED "
            + "WHERE h.holdId = :holdId "
            + "AND h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.EXPIRED")
    int markCancelledFromExpired(@Param("holdId") String holdId);

    /** The §8.1 sweep read over idx_holds_expiry, scoped to one (store, date). */
    @Query("SELECT h FROM HoldEntity h WHERE h.storeId = :storeId AND h.date = :date "
            + "AND h.status = dev.freshslot.service.persistence.v2.HoldEntity.Status.ACTIVE "
            + "AND h.expiresAt < :now ORDER BY h.expiresAt ASC, h.holdId ASC")
    List<HoldEntity> findExpirable(@Param("storeId") String storeId, @Param("date") LocalDate date,
                                   @Param("now") Instant now);

    /** Unexpired-hold count for one window — the §2.4 {@code activeHolds} read (post-sweep). */
    long countByWindowIdAndStatus(String windowId, HoldEntity.Status status);
}
