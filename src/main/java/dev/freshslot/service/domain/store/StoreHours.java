package dev.freshslot.service.domain.store;

import java.time.DayOfWeek;
import java.time.LocalTime;

/**
 * One day's operating hours, store-local. A window exists only when it lies
 * entirely within these hours (PRD 6 R-6d).
 */
public record StoreHours(LocalTime open, LocalTime close) {

    private static final StoreHours WEEKDAY_DEFAULT = new StoreHours(LocalTime.of(7, 0), LocalTime.of(22, 0));
    private static final StoreHours SUNDAY_DEFAULT = new StoreHours(LocalTime.of(9, 0), LocalTime.of(19, 0));

    /** The R-6d network defaults: Mon–Sat 07:00–22:00, Sun 09:00–19:00. */
    public static StoreHours defaultFor(DayOfWeek dayOfWeek) {
        return dayOfWeek == DayOfWeek.SUNDAY ? SUNDAY_DEFAULT : WEEKDAY_DEFAULT;
    }

    /** Whether [start, end] lies entirely within the day's hours (boundaries inclusive). */
    public boolean contains(LocalTime start, LocalTime end) {
        return !start.isBefore(open) && !end.isAfter(close);
    }
}
