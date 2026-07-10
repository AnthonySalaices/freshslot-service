package dev.freshslot.service.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SlotCapacityRepository extends JpaRepository<SlotCapacityEntity, String> {

    /**
     * Create the ledger row for a slot if it does not exist yet, without touching
     * it when it does. Single atomic statement, safe under concurrent first
     * bookings of the same slot (H2 MERGE takes the row lock).
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            MERGE INTO slot_capacity AS t
            USING (VALUES (:slotId, :capacity)) AS s(slot_id, capacity)
            ON t.slot_id = s.slot_id
            WHEN NOT MATCHED THEN INSERT (slot_id, capacity, reserved) VALUES (s.slot_id, s.capacity, 0)
            """)
    void ensureRow(@Param("slotId") String slotId, @Param("capacity") int capacity);

    /**
     * The one and only way a booking consumes capacity: a conditional atomic
     * decrement of headroom. Returns 0 (and consumes nothing) when the slot is
     * full — the caller maps that to SLOT_FULL. Under concurrency the database
     * serializes updates on the row, so the guard can never be overtaken.
     */
    @Modifying
    @Query("UPDATE SlotCapacityEntity c SET c.reserved = c.reserved + 1 "
            + "WHERE c.slotId = :slotId AND c.reserved < c.capacity")
    int tryConsume(@Param("slotId") String slotId);

    /** Releases one unit, guarded so a release can never push the ledger negative. */
    @Modifying
    @Query("UPDATE SlotCapacityEntity c SET c.reserved = c.reserved - 1 "
            + "WHERE c.slotId = :slotId AND c.reserved > 0")
    int release(@Param("slotId") String slotId);
}
