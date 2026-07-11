package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface PoolHourRepository extends JpaRepository<PoolHourEntity, PoolHourEntity.Key> {

    /**
     * Create one pool-hour row if it does not exist yet, without touching it
     * when it does (an existing row's {@code committed} is live state). Single
     * atomic statement, safe under concurrent first commitments of the same
     * hour — the exact {@code slot_capacity.ensureRow} pattern.
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            MERGE INTO pool_hours AS t
            USING (VALUES (:storeId, CAST(:date AS DATE), :poolType, :hour, :size)) AS s(store_id, date, pool_type, "hour", size)
            ON t.store_id = s.store_id AND t.date = s.date AND t.pool_type = s.pool_type AND t."hour" = s."hour"
            WHEN NOT MATCHED THEN INSERT (store_id, date, pool_type, "hour", size, committed)
                VALUES (s.store_id, s.date, s.pool_type, s."hour", s.size, 0)
            """)
    void ensureRow(@Param("storeId") String storeId, @Param("date") LocalDate date,
                   @Param("poolType") String poolType, @Param("hour") int hour,
                   @Param("size") int size);

    /**
     * G3 — the one and only way a booking commits a pool unit-hour: a
     * conditional atomic increment guarded by {@code committed < size}.
     * Returns 0 (and commits nothing) when the hour is exhausted — the caller
     * maps that to POOL_EXHAUSTED and rolls back the whole delta pass.
     */
    @Modifying
    @Query("UPDATE PoolHourEntity p SET p.committed = p.committed + 1 "
            + "WHERE p.storeId = :storeId AND p.date = :date AND p.poolType = :poolType "
            + "AND p.hour = :hour AND p.committed < p.size")
    int tryCommit(@Param("storeId") String storeId, @Param("date") LocalDate date,
                  @Param("poolType") String poolType, @Param("hour") int hour);

    /** G4 — releases one unit-hour, guarded so committed can never go negative. */
    @Modifying
    @Query("UPDATE PoolHourEntity p SET p.committed = p.committed - 1 "
            + "WHERE p.storeId = :storeId AND p.date = :date AND p.poolType = :poolType "
            + "AND p.hour = :hour AND p.committed > 0")
    int release(@Param("storeId") String storeId, @Param("date") LocalDate date,
                @Param("poolType") String poolType, @Param("hour") int hour);

    List<PoolHourEntity> findByStoreIdAndDateAndPoolType(String storeId, LocalDate date, String poolType);

    List<PoolHourEntity> findByStoreIdAndDate(String storeId, LocalDate date);
}
