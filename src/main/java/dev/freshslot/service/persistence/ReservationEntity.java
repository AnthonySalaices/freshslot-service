package dev.freshslot.service.persistence;

import dev.freshslot.service.domain.CustomerTier;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

@Entity
@Table(name = "reservations", indexes = @Index(name = "idx_reservations_slot", columnList = "slotId"))
public class ReservationEntity {

    public enum Status { CONFIRMED, CANCELLED }

    @Id
    @Column(length = 64)
    private String reservationId;

    @Column(nullable = false, length = 64)
    private String slotId;

    @Column(nullable = false, length = 128)
    private String customerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CustomerTier customerTier;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(length = 64)
    private String rescheduledFrom;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    /** Optimistic lock: concurrent reschedule/cancel of the same reservation cannot cross. */
    @Version
    private long version;

    protected ReservationEntity() {
    }

    public ReservationEntity(String reservationId, String slotId, String customerId,
                             CustomerTier customerTier, Instant createdAt) {
        this.reservationId = reservationId;
        this.slotId = slotId;
        this.customerId = customerId;
        this.customerTier = customerTier;
        this.status = Status.CONFIRMED;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public String reservationId() {
        return reservationId;
    }

    public String slotId() {
        return slotId;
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

    public Instant createdAt() {
        return createdAt;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public boolean isConfirmed() {
        return status == Status.CONFIRMED;
    }

    public void moveTo(String newSlotId, Instant at) {
        this.rescheduledFrom = this.slotId;
        this.slotId = newSlotId;
        this.updatedAt = at;
    }

    public void cancel() {
        this.status = Status.CANCELLED;
    }
}
