package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.v2.IdempotencyRecordEntity;
import dev.freshslot.service.persistence.v2.IdempotencyRecordRepository;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/**
 * The §4.9 idempotency flow around the four keyed POSTs (R-12e). The claim is
 * G16 — a PK INSERT of the (concrete-path, key) row in its OWN short
 * transaction, never inside the booking transaction (two-phase discipline) —
 * and the verdict tree on collision is exactly the spec's: expired → purge +
 * re-claim; PENDING (a concurrent duplicate still in flight) → 409
 * IDEMPOTENCY_CONFLICT, failing closed (DR-5); COMPLETE + same body-hash →
 * replay the stored bytes verbatim; COMPLETE + different body → 409.
 */
@Service
public class IdempotencyService {

    /** The R-12e header format; anything else is a 400 before anything executes. */
    private static final String KEY_PATTERN = "[A-Za-z0-9_-]{1,64}";

    private final IdempotencyRecordRepository repository;
    private final V2Policy v2Policy;
    private final TransactionTemplate shortTx;

    public IdempotencyService(IdempotencyRecordRepository repository, V2Policy v2Policy,
                              PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.v2Policy = v2Policy;
        this.shortTx = new TransactionTemplate(transactionManager);
    }

    public static boolean validKey(String key) {
        return key != null && key.matches(KEY_PATTERN);
    }

    /** SHA-256 of the raw request bytes, hex — the same-body test of R-12e. */
    public static String bodyHash(byte[] body) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JVM without SHA-256", impossible);
        }
    }

    /** The claim verdict: execute, replay these stored bytes, or fail closed. */
    public sealed interface Outcome {
        record Execute() implements Outcome {
        }

        record Replay(int statusCode, byte[] body) implements Outcome {
        }

        record Conflict() implements Outcome {
        }
    }

    /**
     * G16 + the §4.9 collision tree. Retries once after purging an expired
     * row or losing an insert race — both leave the row in a decided state,
     * so the second pass always terminates.
     */
    public Outcome claim(String route, String key, String bodySha256, Instant now) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (tryInsert(route, key, bodySha256, now)) {
                return new Outcome.Execute();
            }
            Optional<IdempotencyRecordEntity> row =
                    repository.findById(new IdempotencyRecordEntity.Key(route, key));
            if (row.isEmpty()) {
                continue; // a racer purged the expired row; try to claim again
            }
            IdempotencyRecordEntity record = row.get();
            if (record.expired(now)) {
                // Lazy purge (§4.9): rowcount 1 frees the key for our retry.
                shortTx.executeWithoutResult(status ->
                        repository.purgeExpired(route, key, now));
                continue;
            }
            if (record.state() == IdempotencyRecordEntity.State.PENDING) {
                return new Outcome.Conflict(); // in-flight duplicate fails closed (DR-5)
            }
            if (!record.bodySha256().equals(bodySha256)) {
                return new Outcome.Conflict(); // same key, different body (AC-12.7)
            }
            return new Outcome.Replay(record.statusCode(),
                    record.responseBody().getBytes(StandardCharsets.UTF_8));
        }
        return new Outcome.Conflict(); // two lost races: fail closed
    }

    /** Store the first completed 2xx/4xx outcome, byte-verbatim (own short tx). */
    public void complete(String route, String key, int statusCode, byte[] body) {
        shortTx.executeWithoutResult(status -> repository.complete(
                route, key, statusCode, new String(body, StandardCharsets.UTF_8)));
    }

    /** 5xx/unexpected: never stored — drop the claim so an honest retry re-executes. */
    public void abandon(String route, String key) {
        shortTx.executeWithoutResult(status -> repository.abandon(route, key));
    }

    /** The G16 claim insert; false on an existing row or a lost race — same collision path. */
    private boolean tryInsert(String route, String key, String bodySha256, Instant now) {
        try {
            Boolean claimed = shortTx.execute(status ->
                    repository.tryClaim(route, key, bodySha256, now,
                            now.plusSeconds(v2Policy.idempotencyTtlSeconds())) == 1);
            return Boolean.TRUE.equals(claimed);
        } catch (DataAccessException lostInsertRace) {
            return false;
        }
    }
}
