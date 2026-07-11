package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;

/**
 * One idempotency claim (TECH-SPEC §4.9): scope is the CONCRETE request path
 * plus the key (DR-5), the claim is the PK INSERT itself (G16), and the first
 * completed 2xx/4xx outcome is stored as the exact serialized bytes — replay
 * never re-renders, so a Jackson upgrade or field reorder can never break
 * "byte-identical" (R-12e). 5xx outcomes are never stored; expired rows are
 * purged lazily on collision, never by a sweeper.
 */
@Entity
@Table(name = "idempotency_records")
@IdClass(IdempotencyRecordEntity.Key.class)
public class IdempotencyRecordEntity {

    public enum State { PENDING, COMPLETE }

    /** The composite (route, key) primary key — G16's single-execution claim. */
    public static class Key implements Serializable {

        private String route;
        private String idemKey;

        public Key() {
        }

        public Key(String route, String idemKey) {
            this.route = route;
            this.idemKey = idemKey;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key
                    && route.equals(key.route) && idemKey.equals(key.idemKey);
        }

        @Override
        public int hashCode() {
            return route.hashCode() * 31 + idemKey.hashCode();
        }
    }

    @Id
    @Column(length = 128)
    private String route;

    @Id
    @Column(name = "idem_key", length = 64)
    private String idemKey;

    /** SHA-256 of the raw request bytes — the R-12e same-body test. */
    @Column(name = "body_sha256", nullable = false, length = 64)
    private String bodySha256;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private State state;

    @Column(name = "status_code")
    private Integer statusCode;

    /** Stored verbatim; replayed byte-identical. */
    @Lob
    @Column(name = "response_body")
    private String responseBody;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** created + 86 400 s on the request clock; after this the key is forgotten. */
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** Rows are written only by the repository's guarded native statements. */
    protected IdempotencyRecordEntity() {
    }

    public String route() {
        return route;
    }

    public String idemKey() {
        return idemKey;
    }

    public String bodySha256() {
        return bodySha256;
    }

    public State state() {
        return state;
    }

    public Integer statusCode() {
        return statusCode;
    }

    public String responseBody() {
        return responseBody;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    /** Retention is 86 400 s from creation; strictly after that the key is reusable. */
    public boolean expired(Instant now) {
        return expiresAt.isBefore(now);
    }
}
