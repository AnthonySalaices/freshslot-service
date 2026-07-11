package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.Objects;

/**
 * THE pool ledger (TECH-SPEC §4.3): one row per (store, date, poolType, hour)
 * in the pool-hour domain, materializing R-7c unit-commitments. Rows are
 * created lazily by {@code PoolLedger.prepare} — outside the booking
 * transaction, MERGE-if-missing — and {@code committed} moves only through the
 * G3/G4 conditional updates on the repository, never read-modify-write.
 * {@code size} is copied from {@code resource_pools} at row creation.
 */
@Entity
@Table(name = "pool_hours")
@IdClass(PoolHourEntity.Key.class)
public class PoolHourEntity {

    @Id
    @Column(name = "store_id", length = 16)
    private String storeId;

    @Id
    @Column(name = "date")
    private LocalDate date;

    @Id
    @Column(name = "pool_type", length = 12)
    private String poolType;

    /** Quoted: HOUR is an H2 reserved word; the schema keeps the spec's column name. */
    @Id
    @Column(name = "\"hour\"")
    private int hour;

    @Column(nullable = false)
    private int size;

    @Column(nullable = false)
    private int committed;

    protected PoolHourEntity() {
    }

    public String storeId() {
        return storeId;
    }

    public LocalDate date() {
        return date;
    }

    public String poolType() {
        return poolType;
    }

    public int hour() {
        return hour;
    }

    public int size() {
        return size;
    }

    public int committed() {
        return committed;
    }

    public static class Key implements Serializable {

        private String storeId;
        private LocalDate date;
        private String poolType;
        private int hour;

        protected Key() {
        }

        public Key(String storeId, LocalDate date, String poolType, int hour) {
            this.storeId = storeId;
            this.date = date;
            this.poolType = poolType;
            this.hour = hour;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && Objects.equals(storeId, other.storeId)
                    && Objects.equals(date, other.date)
                    && Objects.equals(poolType, other.poolType)
                    && hour == other.hour;
        }

        @Override
        public int hashCode() {
            return Objects.hash(storeId, date, poolType, hour);
        }
    }
}
