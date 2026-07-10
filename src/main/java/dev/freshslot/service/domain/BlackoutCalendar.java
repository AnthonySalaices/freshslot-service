package dev.freshslot.service.domain;

import java.time.LocalDate;

/** Which dates offer no service at all. Backed by the persisted holiday calendar. */
public interface BlackoutCalendar {

    boolean isBlackout(LocalDate date);
}
