package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;

/**
 * The G15 mutation counter and snapshot-seq allocator (TECH-SPEC §5.1, §8.3).
 * The counter moves ONLY through the conditional pair below: every counted
 * mutation increments, and the threshold claim's rowcount elects exactly one
 * transaction per crossing to take the MUTATION_THRESHOLD snapshot — never an
 * if-then-write, so two mutations crossing 25 together cannot both snapshot.
 */
public interface StoreDateMetaRepository extends JpaRepository<StoreDateMetaEntity, StoreDateMetaEntity.Key> {

    /**
     * Create the (store, date) row if missing, never touching a live one
     * ({@code mutations}/{@code last_seq} are live state). Single atomic
     * statement, the {@code pool_hours.ensureRow} pattern. Called from
     * prepare phases AND — uniquely among row creators — as the counter's
     * same-transaction fallback on a scope's very first mutation: this row is
     * the last lock in the §5.3 order, so the in-transaction MERGE cannot
     * introduce an ordering hazard the way a counter-row MERGE earlier in the
     * order would.
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            MERGE INTO store_date_meta AS t
            USING (VALUES (:storeId, CAST(:date AS DATE))) AS s(store_id, date)
            ON t.store_id = s.store_id AND t.date = s.date
            WHEN NOT MATCHED THEN INSERT (store_id, date, mutations, last_seq)
                VALUES (s.store_id, s.date, 0, 0)
            """)
    void ensureRow(@Param("storeId") String storeId, @Param("date") LocalDate date);

    /** G15, first half — count one mutation. Rowcount 0 means the row does not exist yet. */
    @Modifying
    @Query("UPDATE StoreDateMetaEntity m SET m.mutations = m.mutations + 1 "
            + "WHERE m.storeId = :storeId AND m.date = :date")
    int increment(@Param("storeId") String storeId, @Param("date") LocalDate date);

    /**
     * G15, second half — the threshold claim: rowcount 1 elects THIS
     * transaction to take the snapshot at the seq it just allocated; the
     * reset to 0 makes the next crossing require a full threshold again
     * (AC-15.2). Runs immediately after {@link #increment} in the same
     * transaction, where the increment's row lock serializes rivals.
     */
    @Modifying
    @Query("UPDATE StoreDateMetaEntity m SET m.mutations = 0, m.lastSeq = m.lastSeq + 1 "
            + "WHERE m.storeId = :storeId AND m.date = :date AND m.mutations >= :threshold")
    int claimThreshold(@Param("storeId") String storeId, @Param("date") LocalDate date,
                       @Param("threshold") int threshold);

    /**
     * The manual-snapshot claim (AC-15.3): unconditionally allocate the next
     * seq and reset the counter — an on-demand snapshot at counter 24 makes
     * the next mutation 1 of 25, not 25 of 25.
     */
    @Modifying
    @Query("UPDATE StoreDateMetaEntity m SET m.mutations = 0, m.lastSeq = m.lastSeq + 1 "
            + "WHERE m.storeId = :storeId AND m.date = :date")
    int claimManual(@Param("storeId") String storeId, @Param("date") LocalDate date);

    /** The just-allocated seq, read scalar (bypasses the persistence context) in the claiming transaction. */
    @Query("SELECT m.lastSeq FROM StoreDateMetaEntity m WHERE m.storeId = :storeId AND m.date = :date")
    Integer lastSeq(@Param("storeId") String storeId, @Param("date") LocalDate date);
}
