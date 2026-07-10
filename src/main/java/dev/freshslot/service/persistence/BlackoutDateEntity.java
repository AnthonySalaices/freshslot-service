package dev.freshslot.service.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;

/** One holiday on which no slots exist. Seeded idempotently at startup. */
@Entity
@Table(name = "blackout_dates")
public class BlackoutDateEntity {

    @Id
    private LocalDate date;

    @Column(length = 128)
    private String label;

    protected BlackoutDateEntity() {
    }

    public BlackoutDateEntity(LocalDate date, String label) {
        this.date = date;
        this.label = label;
    }

    public LocalDate date() {
        return date;
    }
}
