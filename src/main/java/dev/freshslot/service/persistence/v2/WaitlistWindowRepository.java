package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WaitlistWindowRepository extends JpaRepository<WaitlistWindowEntity, String> {

    /**
     * Create the window's queue counter row if missing, never touching a live
     * one. Called from the prepare phase only — outside the join transaction.
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            MERGE INTO waitlist_windows AS t
            USING (VALUES (:windowId)) AS s(window_id)
            ON t.window_id = s.window_id
            WHEN NOT MATCHED THEN INSERT (window_id, active_count, total_joined)
                VALUES (s.window_id, 0, 0)
            """)
    void ensureRow(@Param("windowId") String windowId);

    /**
     * G9 — take one queue seat and allocate the next FIFO sequence number in
     * a single conditional atomic update. Rowcount 0 means the queue is at
     * depth (WAITLIST_FULL upstream). The caller reads {@code total_joined}
     * back in the same transaction — the row is locked, so the value is this
     * join's seq, exactly.
     */
    @Modifying
    @Query("UPDATE WaitlistWindowEntity w SET w.activeCount = w.activeCount + 1, "
            + "w.totalJoined = w.totalJoined + 1 "
            + "WHERE w.windowId = :windowId AND w.activeCount < :depth")
    int tryJoin(@Param("windowId") String windowId, @Param("depth") int depth);

    /** Give one seat back on any ACTIVE-exit transition, guarded so it never goes negative. */
    @Modifying
    @Query("UPDATE WaitlistWindowEntity w SET w.activeCount = w.activeCount - 1 "
            + "WHERE w.windowId = :windowId AND w.activeCount > 0")
    int releaseSeat(@Param("windowId") String windowId);
}
