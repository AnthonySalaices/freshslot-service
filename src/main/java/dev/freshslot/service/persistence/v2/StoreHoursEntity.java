package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.LocalTime;
import java.util.Objects;

/**
 * One store's operating hours for one day of the week. All 7 rows are seeded
 * per store (PRD 6 R-6d defaults); per-store day-of-week overrides would live
 * here too.
 */
@Entity
@Table(name = "store_hours")
@IdClass(StoreHoursEntity.Key.class)
public class StoreHoursEntity {

    @Id
    @Column(name = "store_id", length = 16)
    private String storeId;

    @Id
    @Column(name = "day_of_week", length = 9)
    private String dayOfWeek;

    @Column(name = "open_time", nullable = false)
    private LocalTime openTime;

    @Column(name = "close_time", nullable = false)
    private LocalTime closeTime;

    protected StoreHoursEntity() {
    }

    public StoreHoursEntity(String storeId, String dayOfWeek, LocalTime openTime, LocalTime closeTime) {
        this.storeId = storeId;
        this.dayOfWeek = dayOfWeek;
        this.openTime = openTime;
        this.closeTime = closeTime;
    }

    public String storeId() {
        return storeId;
    }

    public String dayOfWeek() {
        return dayOfWeek;
    }

    public LocalTime openTime() {
        return openTime;
    }

    public LocalTime closeTime() {
        return closeTime;
    }

    public static class Key implements Serializable {

        private String storeId;
        private String dayOfWeek;

        protected Key() {
        }

        public Key(String storeId, String dayOfWeek) {
            this.storeId = storeId;
            this.dayOfWeek = dayOfWeek;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && Objects.equals(storeId, other.storeId)
                    && Objects.equals(dayOfWeek, other.dayOfWeek);
        }

        @Override
        public int hashCode() {
            return Objects.hash(storeId, dayOfWeek);
        }
    }
}
