package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Objects;

/**
 * A per-(store, date) hours override (PRD 6 R-6e): reduced/extended hours, or
 * a full-day closure ({@code closed}, times null). Beats the day-of-week row.
 */
@Entity
@Table(name = "store_holiday_overrides")
@IdClass(StoreHolidayOverrideEntity.Key.class)
public class StoreHolidayOverrideEntity {

    @Id
    @Column(name = "store_id", length = 16)
    private String storeId;

    @Id
    @Column(name = "date")
    private LocalDate date;

    @Column(nullable = false)
    private boolean closed;

    @Column(name = "open_time")
    private LocalTime openTime;

    @Column(name = "close_time")
    private LocalTime closeTime;

    protected StoreHolidayOverrideEntity() {
    }

    public StoreHolidayOverrideEntity(String storeId, LocalDate date, boolean closed,
                                      LocalTime openTime, LocalTime closeTime) {
        this.storeId = storeId;
        this.date = date;
        this.closed = closed;
        this.openTime = openTime;
        this.closeTime = closeTime;
    }

    public String storeId() {
        return storeId;
    }

    public LocalDate date() {
        return date;
    }

    public boolean closed() {
        return closed;
    }

    public LocalTime openTime() {
        return openTime;
    }

    public LocalTime closeTime() {
        return closeTime;
    }

    /** Whether this row already matches the seed values (restart no-op check). */
    public boolean matches(boolean closed, LocalTime openTime, LocalTime closeTime) {
        return this.closed == closed
                && Objects.equals(this.openTime, openTime)
                && Objects.equals(this.closeTime, closeTime);
    }

    /** Applies changed seed/config values in place (SEED-DATA §1). */
    public void updateTo(boolean closed, LocalTime openTime, LocalTime closeTime) {
        this.closed = closed;
        this.openTime = openTime;
        this.closeTime = closeTime;
    }

    public static class Key implements Serializable {

        private String storeId;
        private LocalDate date;

        protected Key() {
        }

        public Key(String storeId, LocalDate date) {
            this.storeId = storeId;
            this.date = date;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && Objects.equals(storeId, other.storeId)
                    && Objects.equals(date, other.date);
        }

        @Override
        public int hashCode() {
            return Objects.hash(storeId, date);
        }
    }
}
