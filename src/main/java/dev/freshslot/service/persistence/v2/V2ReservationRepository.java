package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface V2ReservationRepository extends JpaRepository<V2ReservationEntity, String> {

    /**
     * G14 — the cancel transition as a conditional atomic update: rowcount 1
     * elects THIS caller to perform the counter releases; rowcount 0 means
     * another cancel already ran (idempotent 204, release nothing). Exactly-
     * once release under concurrent double-DELETE is this rowcount, never an
     * if-then-write.
     */
    @Modifying
    @Query("UPDATE V2ReservationEntity r SET r.status = dev.freshslot.service.persistence.v2.V2ReservationEntity.Status.CANCELLED, "
            + "r.updatedAt = :at "
            + "WHERE r.reservationId = :reservationId "
            + "AND r.status = dev.freshslot.service.persistence.v2.V2ReservationEntity.Status.CONFIRMED")
    int markCancelled(@Param("reservationId") String reservationId, @Param("at") Instant at);
}
