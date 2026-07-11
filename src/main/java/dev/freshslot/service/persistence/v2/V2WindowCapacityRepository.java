package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;

public interface V2WindowCapacityRepository extends JpaRepository<V2WindowCapacityEntity, String> {

    /**
     * Create the window's cap row if missing, never touching a live one.
     * Called from the prepare phase only — outside the booking transaction.
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            MERGE INTO v2_window_capacity AS t
            USING (VALUES (:windowId, :storeId, CAST(:date AS DATE), :serviceType, :capacity))
                AS s(window_id, store_id, date, service_type, capacity)
            ON t.window_id = s.window_id
            WHEN NOT MATCHED THEN INSERT (window_id, store_id, date, service_type, capacity, booked)
                VALUES (s.window_id, s.store_id, s.date, s.service_type, s.capacity, 0)
            """)
    void ensureRow(@Param("windowId") String windowId, @Param("storeId") String storeId,
                   @Param("date") LocalDate date, @Param("serviceType") String serviceType,
                   @Param("capacity") int capacity);

    /**
     * G5 — conditional atomic consumption of one window unit, guarded by
     * {@code booked < capacity}. Rowcount 0 means SLOT_FULL upstream.
     */
    @Modifying
    @Query("UPDATE V2WindowCapacityEntity w SET w.booked = w.booked + 1 "
            + "WHERE w.windowId = :windowId AND w.booked < w.capacity")
    int tryConsume(@Param("windowId") String windowId);

    /** G6 — releases one unit, guarded so booked can never go negative. */
    @Modifying
    @Query("UPDATE V2WindowCapacityEntity w SET w.booked = w.booked - 1 "
            + "WHERE w.windowId = :windowId AND w.booked > 0")
    int release(@Param("windowId") String windowId);
}
