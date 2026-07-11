package dev.freshslot.service.domain.store;

import java.time.LocalDate;
import java.time.LocalTime;

/**
 * A per-(store, date) hours override (PRD 6 R-6e): either reduced/extended
 * hours for the date, or a full-day closure ({@code closed}, in which case the
 * times are null). Beats the day-of-week hours; distinct from the global
 * blackout calendar, which removes the day for every store.
 */
public record HolidayOverride(LocalDate date, boolean closed, LocalTime open, LocalTime close) {
}
