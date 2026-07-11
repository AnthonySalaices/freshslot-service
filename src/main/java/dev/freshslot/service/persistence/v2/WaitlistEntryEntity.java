package dev.freshslot.service.persistence.v2;

import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.store.V2ServiceType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One waitlist entry (TECH-SPEC §4.7): the queue is strict FIFO by ascending
 * {@code seq} (allocated from the window counter row's {@code total_joined}),
 * and positions are DERIVED at read time — 1 + count(ACTIVE with smaller
 * seq) — so leaving compacts positions with zero renumbering writes (R-13e).
 * The entry carries the full booking fields of R-12a because a promotion must
 * be able to become a real hold without asking the customer anything.
 */
@Entity
@Table(name = "waitlist_entries",
        uniqueConstraints = @UniqueConstraint(name = "uq_wl_window_seq", columnNames = {"window_id", "seq"}),
        indexes = @Index(name = "idx_wl_window_status", columnList = "window_id, status"))
public class WaitlistEntryEntity {

    public enum Status { ACTIVE, PROMOTED, EXPIRED, CANCELLED }

    @Id
    @Column(name = "waitlist_id", length = 48)
    private String waitlistId;

    @Column(name = "window_id", nullable = false, length = 48)
    private String windowId;

    @Column(name = "store_id", nullable = false, length = 16)
    private String storeId;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Enumerated(EnumType.STRING)
    @Column(name = "service_type", nullable = false, length = 16)
    private V2ServiceType serviceType;

    /** From the window counter's {@code total_joined}; FIFO = ascending seq. */
    @Column(nullable = false)
    private long seq;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Status status;

    @Column(name = "customer_id", nullable = false, length = 64)
    private String customerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "customer_tier", nullable = false, length = 16)
    private CustomerTier customerTier;

    @Column(name = "payload_lbs", precision = 6, scale = 2)
    private BigDecimal payloadLbs;

    @Column(name = "dropoff_lat", precision = 10, scale = 6)
    private BigDecimal dropoffLat;

    @Column(name = "dropoff_lon", precision = 10, scale = 6)
    private BigDecimal dropoffLon;

    @Column(name = "rx_ref", length = 32)
    private String rxRef;

    @Column(name = "controlled")
    private Boolean controlled;

    @Column(name = "id_verification_required")
    private Boolean idVerificationRequired;

    @Column(name = "signature_required")
    private Boolean signatureRequired;

    @Column(name = "service_code", length = 24)
    private String serviceCode;

    /** ON_DEMAND declared basket size, 1..90 (R-17a/R-17d); null for every other type. */
    @Column(name = "item_count")
    private Integer itemCount;

    /** The promotion hold, once PROMOTED (R-13c). */
    @Column(name = "hold_id", length = 48)
    private String holdId;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;

    protected WaitlistEntryEntity() {
    }

    public String waitlistId() {
        return waitlistId;
    }

    public String windowId() {
        return windowId;
    }

    public String storeId() {
        return storeId;
    }

    public LocalDate date() {
        return date;
    }

    public V2ServiceType serviceType() {
        return serviceType;
    }

    public long seq() {
        return seq;
    }

    public Status status() {
        return status;
    }

    public String customerId() {
        return customerId;
    }

    public CustomerTier customerTier() {
        return customerTier;
    }

    public BigDecimal payloadLbs() {
        return payloadLbs;
    }

    public BigDecimal dropoffLat() {
        return dropoffLat;
    }

    public BigDecimal dropoffLon() {
        return dropoffLon;
    }

    public String rxRef() {
        return rxRef;
    }

    public Boolean controlled() {
        return controlled;
    }

    public Boolean idVerificationRequired() {
        return idVerificationRequired;
    }

    public Boolean signatureRequired() {
        return signatureRequired;
    }

    public String serviceCode() {
        return serviceCode;
    }

    public Integer itemCount() {
        return itemCount;
    }

    public String holdId() {
        return holdId;
    }

    public Instant joinedAt() {
        return joinedAt;
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }
}
