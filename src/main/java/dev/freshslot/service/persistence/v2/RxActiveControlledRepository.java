package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RxActiveControlledRepository extends JpaRepository<RxActiveControlledEntity, String> {

    /**
     * G7 — acquire the customer's single controlled-order allowance: a
     * MERGE-when-absent whose rowcount is the verdict. 0 means the allowance
     * is already held (RX_LIMIT upstream); the row lock serializes racing
     * claims so two bookings can never both win.
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            MERGE INTO rx_active_controlled AS t
            USING (VALUES (:customerId, :holderKind, :holderId)) AS s(customer_id, holder_kind, holder_id)
            ON t.customer_id = s.customer_id
            WHEN NOT MATCHED THEN INSERT (customer_id, holder_kind, holder_id)
                VALUES (s.customer_id, s.holder_kind, s.holder_id)
            """)
    int tryClaim(@Param("customerId") String customerId, @Param("holderKind") String holderKind,
                 @Param("holderId") String holderId);

    /**
     * Transfer the allowance to a new holder (hold → reservation on confirm,
     * later work package), guarded on the current holder so a stale transfer
     * moves nothing.
     */
    @Modifying
    @Query("UPDATE RxActiveControlledEntity r SET r.holderKind = :holderKind, r.holderId = :toHolderId "
            + "WHERE r.customerId = :customerId AND r.holderId = :fromHolderId")
    int transfer(@Param("customerId") String customerId, @Param("fromHolderId") String fromHolderId,
                 @Param("holderKind") String holderKind, @Param("toHolderId") String toHolderId);

    /**
     * G8 — release exactly once: the DELETE is guarded on the holder id, so a
     * repeat (or a release racing a fresh claim by the same customer) frees
     * nothing that is not this holder's to free.
     */
    @Modifying
    @Query("DELETE FROM RxActiveControlledEntity r "
            + "WHERE r.customerId = :customerId AND r.holderId = :holderId")
    int releaseHolder(@Param("customerId") String customerId, @Param("holderId") String holderId);
}
