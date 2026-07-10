package dev.freshslot.service.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The per-slot capacity ledger. Rows are created lazily on first booking (the
 * slot catalog is virtual and unbounded); {@code reserved} is only ever moved
 * by the conditional atomic updates in {@link SlotCapacityRepository}, which is
 * what makes overbooking impossible under concurrency.
 */
@Entity
@Table(name = "slot_capacity")
public class SlotCapacityEntity {

    @Id
    @Column(length = 64)
    private String slotId;

    @Column(nullable = false)
    private int capacity;

    @Column(nullable = false)
    private int reserved;

    protected SlotCapacityEntity() {
    }

    public SlotCapacityEntity(String slotId, int capacity) {
        this.slotId = slotId;
        this.capacity = capacity;
        this.reserved = 0;
    }

    public String slotId() {
        return slotId;
    }

    public int capacity() {
        return capacity;
    }

    public int reserved() {
        return reserved;
    }
}
