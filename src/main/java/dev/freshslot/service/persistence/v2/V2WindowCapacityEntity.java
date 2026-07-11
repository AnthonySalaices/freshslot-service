package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.LocalDate;

/**
 * The per-window booking cap C for DRONE_DELIVERY / RX_DELIVERY / ON_DEMAND
 * (TECH-SPEC §4.4). Separate from the frozen v1 {@code slot_capacity} ledger
 * by design: v2 windows have different ids, caps and index needs. AUTO_CARE
 * gets no rows here (C = P — the bay pool is the only constraint, R-11c), and
 * DELIVERY/PICKUP get none either (they consume {@code slot_capacity} through
 * the untouched CapacityLedger, R-7i/DR-2). {@code booked} moves only through
 * the G5/G6 conditional updates.
 */
@Entity
@Table(name = "v2_window_capacity",
        indexes = @Index(name = "idx_v2wc_store_date", columnList = "store_id, date"))
public class V2WindowCapacityEntity {

    @Id
    @Column(name = "window_id", length = 48)
    private String windowId;

    @Column(name = "store_id", nullable = false, length = 16)
    private String storeId;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Column(name = "service_type", nullable = false, length = 16)
    private String serviceType;

    @Column(nullable = false)
    private int capacity;

    @Column(nullable = false)
    private int booked;

    protected V2WindowCapacityEntity() {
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

    public String serviceType() {
        return serviceType;
    }

    public int capacity() {
        return capacity;
    }

    public int booked() {
        return booked;
    }
}
