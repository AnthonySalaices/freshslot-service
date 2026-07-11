package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Waitlist entries with the G10 duplicate guard and guarded status
 * transitions. Like the hold lifecycle, every transition is a conditional
 * atomic update whose rowcount elects exactly one winner — two freeing
 * transactions can never both promote the same entry.
 */
public interface WaitlistEntryRepository extends JpaRepository<WaitlistEntryEntity, String> {

    /**
     * G10 — one ACTIVE entry per (customer, window): a single-statement
     * INSERT…SELECT…WHERE NOT EXISTS. Rowcount 0 means the customer is
     * already queued (ALREADY_WAITLISTED upstream — the caller's rollback
     * then also undoes its G9 seat). Runs inside the join transaction; entity
     * rows have fresh PKs, so there is no ordering hazard (§5.3).
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO waitlist_entries (waitlist_id, window_id, store_id, date, service_type,
                seq, status, customer_id, customer_tier, payload_lbs, dropoff_lat, dropoff_lon,
                rx_ref, controlled, id_verification_required, signature_required, service_code,
                item_count, hold_id, joined_at)
            SELECT :waitlistId, :windowId, :storeId, CAST(:date AS DATE), :serviceType,
                :seq, 'ACTIVE', :customerId, :customerTier, :payloadLbs, :dropoffLat, :dropoffLon,
                :rxRef, :controlled, :idVerificationRequired, :signatureRequired, :serviceCode,
                :itemCount, NULL, :joinedAt
            WHERE NOT EXISTS (SELECT 1 FROM waitlist_entries e
                WHERE e.window_id = :windowId AND e.customer_id = :customerId AND e.status = 'ACTIVE')
            """)
    int tryInsertActive(@Param("waitlistId") String waitlistId, @Param("windowId") String windowId,
                        @Param("storeId") String storeId, @Param("date") LocalDate date,
                        @Param("serviceType") String serviceType, @Param("seq") long seq,
                        @Param("customerId") String customerId, @Param("customerTier") String customerTier,
                        @Param("payloadLbs") BigDecimal payloadLbs, @Param("dropoffLat") BigDecimal dropoffLat,
                        @Param("dropoffLon") BigDecimal dropoffLon, @Param("rxRef") String rxRef,
                        @Param("controlled") Boolean controlled,
                        @Param("idVerificationRequired") Boolean idVerificationRequired,
                        @Param("signatureRequired") Boolean signatureRequired,
                        @Param("serviceCode") String serviceCode, @Param("itemCount") Integer itemCount,
                        @Param("joinedAt") Instant joinedAt);

    /** Promotion transition — exactly one freeing transaction can win an entry. */
    @Modifying
    @Query("UPDATE WaitlistEntryEntity e SET e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.PROMOTED, "
            + "e.holdId = :holdId "
            + "WHERE e.waitlistId = :waitlistId "
            + "AND e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.ACTIVE")
    int markPromoted(@Param("waitlistId") String waitlistId, @Param("holdId") String holdId);

    /** ACTIVE→EXPIRED: the RX_LIMIT skip (§9) and the opportunistic cutoff transition (R-13d). */
    @Modifying
    @Query("UPDATE WaitlistEntryEntity e SET e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.EXPIRED "
            + "WHERE e.waitlistId = :waitlistId "
            + "AND e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.ACTIVE")
    int markExpiredFromActive(@Param("waitlistId") String waitlistId);

    /** PROMOTED→EXPIRED: the promotion hold lapsed or was deleted unclaimed (R-13c). */
    @Modifying
    @Query("UPDATE WaitlistEntryEntity e SET e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.EXPIRED "
            + "WHERE e.waitlistId = :waitlistId "
            + "AND e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.PROMOTED")
    int markExpiredFromPromoted(@Param("waitlistId") String waitlistId);

    /** ACTIVE→CANCELLED: the customer left; the row is retained (DR-6). */
    @Modifying
    @Query("UPDATE WaitlistEntryEntity e SET e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.CANCELLED "
            + "WHERE e.waitlistId = :waitlistId "
            + "AND e.status = dev.freshslot.service.persistence.v2.WaitlistEntryEntity.Status.ACTIVE")
    int markCancelledFromActive(@Param("waitlistId") String waitlistId);

    /** The derived 1-based position: 1 + how many ACTIVE entries queued earlier (R-13e). */
    long countByWindowIdAndStatusAndSeqLessThan(String windowId, WaitlistEntryEntity.Status status, long seq);

    /** Queue depth for one window — the §2.4 {@code waitlistDepth} read. */
    long countByWindowIdAndStatus(String windowId, WaitlistEntryEntity.Status status);

    /** The §9 candidate scan: every ACTIVE entry in the freed (store, date) scope, FIFO-ordered. */
    List<WaitlistEntryEntity> findByStoreIdAndDateAndStatusOrderByJoinedAtAscSeqAsc(
            String storeId, LocalDate date, WaitlistEntryEntity.Status status);
}
