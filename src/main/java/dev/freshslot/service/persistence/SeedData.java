package dev.freshslot.service.persistence;

import dev.freshslot.service.domain.BookingPolicyProperties;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/**
 * Deterministic startup seed: the holiday blackout calendar, taken from the
 * booking policy configuration. Idempotent across restarts — existing rows are
 * left untouched, missing ones are inserted.
 *
 * <p>Nothing else needs seeding: the slot catalog is virtual (a slot exists iff
 * its id is structurally valid, in-hours, and not blacked out), and capacity
 * ledger rows are created lazily on first booking.
 */
@Component
public class SeedData implements ApplicationRunner {

    private final BookingPolicyProperties policy;
    private final BlackoutDateRepository blackouts;

    public SeedData(BookingPolicyProperties policy, BlackoutDateRepository blackouts) {
        this.policy = policy;
        this.blackouts = blackouts;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        for (LocalDate date : policy.blackoutDates()) {
            if (!blackouts.existsById(date)) {
                blackouts.save(new BlackoutDateEntity(date, "holiday blackout"));
            }
        }
    }
}
