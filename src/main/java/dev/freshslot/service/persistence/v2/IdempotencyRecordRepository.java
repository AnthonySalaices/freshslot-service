package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

/**
 * Conditional statements for the §4.9 idempotency flow. The claim itself is
 * the PK INSERT (G16, via {@code save} + flush in its own short transaction);
 * everything after the claim is a guarded UPDATE/DELETE so racing repeats and
 * lazy expiry purges can never double-apply.
 */
public interface IdempotencyRecordRepository
        extends JpaRepository<IdempotencyRecordEntity, IdempotencyRecordEntity.Key> {

    /**
     * G16 — the single-execution claim: INSERT the PENDING row iff the
     * (route, key) scope is unclaimed. Rowcount 0 → the §4.9 collision tree;
     * the WHERE-NOT-EXISTS keeps an existing row untouched (a JPA merge
     * would silently overwrite a completed outcome). The residual two-writer
     * race resolves as a PK violation for the loser — same collision path.
     */
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO idempotency_records (route, idem_key, body_sha256, state,
                status_code, response_body, created_at, expires_at)
            SELECT :route, :idemKey, :bodySha256, 'PENDING', NULL, NULL, :createdAt, :expiresAt
            WHERE NOT EXISTS (SELECT 1 FROM idempotency_records r
                WHERE r.route = :route AND r.idem_key = :idemKey)
            """)
    int tryClaim(@Param("route") String route, @Param("idemKey") String idemKey,
                 @Param("bodySha256") String bodySha256, @Param("createdAt") Instant createdAt,
                 @Param("expiresAt") Instant expiresAt);

    /** Store the first completed outcome, exactly once (guarded on PENDING). */
    @Modifying
    @Query("UPDATE IdempotencyRecordEntity r SET r.state = dev.freshslot.service.persistence.v2.IdempotencyRecordEntity.State.COMPLETE, "
            + "r.statusCode = :statusCode, r.responseBody = :responseBody "
            + "WHERE r.route = :route AND r.idemKey = :idemKey "
            + "AND r.state = dev.freshslot.service.persistence.v2.IdempotencyRecordEntity.State.PENDING")
    int complete(@Param("route") String route, @Param("idemKey") String idemKey,
                 @Param("statusCode") int statusCode, @Param("responseBody") String responseBody);

    /** 5xx/unexpected outcomes are never stored: drop the PENDING claim so a retry re-executes. */
    @Modifying
    @Query("DELETE FROM IdempotencyRecordEntity r "
            + "WHERE r.route = :route AND r.idemKey = :idemKey "
            + "AND r.state = dev.freshslot.service.persistence.v2.IdempotencyRecordEntity.State.PENDING")
    int abandon(@Param("route") String route, @Param("idemKey") String idemKey);

    /**
     * Lazy expiry purge on collision: rowcount 1 means THIS caller freed the
     * key and may re-claim; 0 means a racing request purged (and likely
     * re-claimed) it first.
     */
    @Modifying
    @Query("DELETE FROM IdempotencyRecordEntity r "
            + "WHERE r.route = :route AND r.idemKey = :idemKey AND r.expiresAt < :now")
    int purgeExpired(@Param("route") String route, @Param("idemKey") String idemKey,
                     @Param("now") Instant now);
}
