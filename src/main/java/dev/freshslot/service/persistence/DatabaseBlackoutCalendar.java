package dev.freshslot.service.persistence;

import dev.freshslot.service.domain.BlackoutCalendar;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Blackout calendar backed by the {@code blackout_dates} table. The calendar is
 * tiny and static per deployment, so it is memoized on first use (after the
 * startup seeder has run); concurrent first loads race harmlessly.
 */
@Component
public class DatabaseBlackoutCalendar implements BlackoutCalendar {

    private final BlackoutDateRepository repository;
    private volatile Set<LocalDate> cache;

    public DatabaseBlackoutCalendar(BlackoutDateRepository repository) {
        this.repository = repository;
    }

    @Override
    public boolean isBlackout(LocalDate date) {
        Set<LocalDate> dates = cache;
        if (dates == null) {
            dates = repository.findAll().stream()
                    .map(BlackoutDateEntity::date)
                    .collect(Collectors.toUnmodifiableSet());
            cache = dates;
        }
        return dates.contains(date);
    }
}
