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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A capacity hold (TECH-SPEC §4.6): the reservation-before-the-reservation of
 * PRD 12, plus PRD 13's promotion flavor. A hold's commitment lives in the
 * ordinary counters from the moment it is created — {@code booked} and
 * {@code committed} count "active reservations + unexpired holds" as ONE
 * number — so confirm moves nothing and release binds to the single
 * ACTIVE-exit transition (G11 expiry / G13 delete), wherever it happens.
 * All transitions are conditional updates on {@link HoldRepository}; the
 * rowcount elects exactly one releaser, never an if-then-write.
 */
@Entity
@Table(name = "holds", indexes = {
        @Index(name = "idx_holds_window_status", columnList = "window_id, status"),
        @Index(name = "idx_holds_store_date_status", columnList = "store_id, date, status"),
        @Index(name = "idx_holds_expiry", columnList = "status, expires_at")})
public class HoldEntity {

    /** CART = R-12a checkout hold (600 s); PROMOTION = R-13c waitlist hold (900 s). */
    public enum Kind { CART, PROMOTION }

    public enum Status { ACTIVE, CONFIRMED, EXPIRED, CANCELLED }

    @Id
    @Column(name = "hold_id", length = 48)
    private String holdId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private Kind kind;

    @Column(name = "window_id", nullable = false, length = 48)
    private String windowId;

    @Column(name = "store_id", nullable = false, length = 16)
    private String storeId;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Enumerated(EnumType.STRING)
    @Column(name = "service_type", nullable = false, length = 16)
    private V2ServiceType serviceType;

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

    /** Opaque pharmacy reference (R-9e): echoed on the view, never anywhere else. */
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

    /** ON_DEMAND declared basket size, 1..90 (R-17a); null for every other type. */
    @Column(name = "item_count")
    private Integer itemCount;

    /** Frozen at hold creation (R-14d); zeros until the PRD 14 schedule lands. */
    @Column(name = "base_fee_cents", nullable = false)
    private int baseFeeCents;

    @Column(name = "surge_fee_cents", nullable = false)
    private int surgeFeeCents;

    @Column(name = "total_fee_cents", nullable = false)
    private int totalFeeCents;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** createdAt + 600 s (CART) / 900 s (PROMOTION), on the request clock (R-12a/R-13c). */
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** Set by confirm (G12) — the res2- reservation this hold became. */
    @Column(name = "reservation_id", length = 48)
    private String reservationId;

    /** PROMOTION provenance: the waitlist entry this hold promotes. */
    @Column(name = "waitlist_id", length = 48)
    private String waitlistId;

    protected HoldEntity() {
    }

    public HoldEntity(String holdId, Kind kind, String windowId, String storeId, LocalDate date,
                      V2ServiceType serviceType, String customerId, CustomerTier customerTier,
                      Instant createdAt, Instant expiresAt) {
        this.holdId = holdId;
        this.kind = kind;
        this.windowId = windowId;
        this.storeId = storeId;
        this.date = date;
        this.serviceType = serviceType;
        this.status = Status.ACTIVE;
        this.customerId = customerId;
        this.customerTier = customerTier;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String holdId() {
        return holdId;
    }

    public Kind kind() {
        return kind;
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

    public int baseFeeCents() {
        return baseFeeCents;
    }

    public int surgeFeeCents() {
        return surgeFeeCents;
    }

    public int totalFeeCents() {
        return totalFeeCents;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public String reservationId() {
        return reservationId;
    }

    public String waitlistId() {
        return waitlistId;
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    public boolean isControlledRx() {
        return serviceType == V2ServiceType.RX_DELIVERY && Boolean.TRUE.equals(controlled);
    }

    /**
     * The R-12b/R-12c boundary, inclusive on the live side: a hold is lapsed
     * strictly AFTER {@code expiresAt} — confirm at exactly {@code expiresAt}
     * succeeds (AC-12.1), and G11's {@code expires_at < now} predicate agrees.
     */
    public boolean lapsed(Instant now) {
        return status == Status.ACTIVE && expiresAt.isBefore(now);
    }

    public void attachDroneFields(BigDecimal payloadLbs, BigDecimal dropoffLat, BigDecimal dropoffLon) {
        this.payloadLbs = payloadLbs;
        this.dropoffLat = dropoffLat;
        this.dropoffLon = dropoffLon;
    }

    public void attachRxFields(String rxRef, boolean controlled,
                               boolean idVerificationRequired, boolean signatureRequired) {
        this.rxRef = rxRef;
        this.controlled = controlled;
        this.idVerificationRequired = idVerificationRequired;
        this.signatureRequired = signatureRequired;
    }

    public void attachServiceCode(String serviceCode) {
        this.serviceCode = serviceCode;
    }

    /** The R-17a basket size, validated and frozen at hold create (R-17d). */
    public void attachItemCount(Integer itemCount) {
        this.itemCount = itemCount;
    }

    public void attachWaitlistId(String waitlistId) {
        this.waitlistId = waitlistId;
    }

    /** Fee freeze at creation (R-14d mechanics; the schedule itself is a later work package). */
    public void freezeFees(int baseFeeCents, int surgeFeeCents, int totalFeeCents) {
        this.baseFeeCents = baseFeeCents;
        this.surgeFeeCents = surgeFeeCents;
        this.totalFeeCents = totalFeeCents;
    }
}
