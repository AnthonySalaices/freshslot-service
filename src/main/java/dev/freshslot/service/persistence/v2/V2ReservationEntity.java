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
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A v2 reservation (TECH-SPEC §4.5, DR-7): its own table with id prefix
 * {@code res2-}, invisible to the frozen v1 surface and vice versa. Carries
 * the per-type request fields (nullable, echoed on the view) and the fee
 * cents columns — zeros until the PRD 14 schedule lands. The status lifecycle
 * stays the two-value v1 shape; cancel is the G14 conditional transition on
 * the repository so release-exactly-once holds under concurrent DELETEs.
 */
@Entity
@Table(name = "v2_reservations", indexes = {
        @Index(name = "idx_v2res_window", columnList = "window_id"),
        @Index(name = "idx_v2res_store_date", columnList = "store_id, date")})
public class V2ReservationEntity {

    public enum Status { CONFIRMED, CANCELLED }

    @Id
    @Column(name = "reservation_id", length = 48)
    private String reservationId;

    @Column(name = "window_id", nullable = false, length = 48)
    private String windowId;

    @Column(name = "store_id", nullable = false, length = 16)
    private String storeId;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Enumerated(EnumType.STRING)
    @Column(name = "service_type", nullable = false, length = 16)
    private V2ServiceType serviceType;

    @Column(name = "customer_id", nullable = false, length = 64)
    private String customerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "customer_tier", nullable = false, length = 16)
    private CustomerTier customerTier;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "rescheduled_from", length = 48)
    private String rescheduledFrom;

    /** Provenance when created via hold confirm (PRD 12, later work package). */
    @Column(name = "hold_id", length = 48)
    private String holdId;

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

    @Column(name = "base_fee_cents", nullable = false)
    private int baseFeeCents;

    @Column(name = "surge_fee_cents", nullable = false)
    private int surgeFeeCents;

    @Column(name = "total_fee_cents", nullable = false)
    private int totalFeeCents;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Optimistic lock: concurrent reschedules of the same reservation cannot cross. */
    @Version
    private long version;

    protected V2ReservationEntity() {
    }

    public V2ReservationEntity(String reservationId, String windowId, String storeId,
                               LocalDate date, V2ServiceType serviceType,
                               String customerId, CustomerTier customerTier, Instant createdAt) {
        this.reservationId = reservationId;
        this.windowId = windowId;
        this.storeId = storeId;
        this.date = date;
        this.serviceType = serviceType;
        this.customerId = customerId;
        this.customerTier = customerTier;
        this.status = Status.CONFIRMED;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public String reservationId() {
        return reservationId;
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

    public String customerId() {
        return customerId;
    }

    public CustomerTier customerTier() {
        return customerTier;
    }

    public Status status() {
        return status;
    }

    public String rescheduledFrom() {
        return rescheduledFrom;
    }

    public String holdId() {
        return holdId;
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

    public Instant updatedAt() {
        return updatedAt;
    }

    public boolean isConfirmed() {
        return status == Status.CONFIRMED;
    }

    public boolean isControlledRx() {
        return serviceType == V2ServiceType.RX_DELIVERY && Boolean.TRUE.equals(controlled);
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

    /** The R-17a basket size, frozen at commitment like every stored type field. */
    public void attachItemCount(Integer itemCount) {
        this.itemCount = itemCount;
    }

    /** Provenance when created via hold confirm (R-12b); never changes semantics after (DR-13). */
    public void attachHoldProvenance(String holdId) {
        this.holdId = holdId;
    }

    /**
     * The R-14d freeze: at booking these are the at-commitment quote, on a
     * confirm they are COPIED from the hold — never recomputed (R-12b).
     */
    public void freezeFees(int baseFeeCents, int surgeFeeCents, int totalFeeCents) {
        this.baseFeeCents = baseFeeCents;
        this.surgeFeeCents = surgeFeeCents;
        this.totalFeeCents = totalFeeCents;
    }

    /** A reschedule may cross dates and stores; the type is locked for life (R-7h). */
    public void moveTo(String newWindowId, String newStoreId, LocalDate newDate, Instant at) {
        this.rescheduledFrom = this.windowId;
        this.windowId = newWindowId;
        this.storeId = newStoreId;
        this.date = newDate;
        this.updatedAt = at;
    }
}
