package dev.freshslot.service.domain.store;

import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.ServiceType;
import dev.freshslot.service.domain.flight.TwilightTable;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The per-type v2 window grid (TECH-SPEC §3): which windows exist on a
 * store-local date, and the one place the 404-vs-STORE_CLOSED split is
 * decided. Off-grid or out-of-envelope windows do not exist (404
 * SLOT_NOT_FOUND; listings omit); in-grid windows outside the day's effective
 * hours are 422 STORE_CLOSED (listings also omit).
 *
 * <p>Grid shapes, DR-1: the v1 pair keeps its frozen 13-start day (08..20,
 * from the untouched booking policy); the pool-gated types sell only windows
 * whose covered hours all lie in the pool-hour domain {08..19}, i.e. every
 * window ends at or before 20:00 — hourly starts 08..19, ON_DEMAND's six
 * even-aligned 2-hour windows, AUTO_CARE spans ending ≤ 20:00.
 * DRONE_DELIVERY is further clipped by the daylight/curfew envelope
 * ({@link TwilightTable} + the 19:00 FAA curfew, R-8d).
 */
@Component
public class WindowGrid {

    /** Per-window booking caps C (R-7d). AUTO_CARE has none: C = P, bays are the only constraint. */
    private static final int DRONE_DELIVERY_CAP = 2;
    private static final int RX_DELIVERY_CAP = 3;
    private static final int ON_DEMAND_CAP = 4;

    /** No drone window may end after 19:00 local (R-8d FAA curfew). */
    private static final int DRONE_CURFEW_END_HOUR = 19;

    private static final Duration DRONE_CUTOFF_LEAD = Duration.ofMinutes(30);
    private static final Duration RX_CUTOFF_LEAD = Duration.ofHours(4);
    private static final Duration ON_DEMAND_END_LEAD = Duration.ofMinutes(30);
    private static final Duration AUTO_CARE_CUTOFF_LEAD = Duration.ofHours(1);

    private final BookingPolicy policy;

    public WindowGrid(BookingPolicy policy) {
        this.policy = policy;
    }

    /** One existing window: identity plus its store-local span. */
    public record Window(WindowId id, LocalTime start, LocalTime end) {
    }

    /** The three-way §3 verdict for one addressed window. */
    public enum Verdict {
        EXISTS,
        /** Off-grid / out-of-envelope: the window does not exist → 404 SLOT_NOT_FOUND. */
        NOT_FOUND,
        /** In-grid but outside the day's effective hours → 422 STORE_CLOSED. */
        STORE_CLOSED
    }

    /**
     * Every window of the type that exists on the date and fits the store's
     * effective hours, in start order. AUTO_CARE without a service code is the
     * per-hour capacity view (R-11f): one 60-minute row per grid hour.
     */
    public List<Window> windowsFor(Store store, LocalDate date, V2ServiceType type) {
        return windowsFor(store, date, type, 1);
    }

    /**
     * As {@link #windowsFor(Store, LocalDate, V2ServiceType)}, with an
     * AUTO_CARE service duration: listed starts are exactly those whose whole
     * span fits the grid and the day's hours (R-11b/R-11f). The duration is
     * ignored for every other type (their spans are fixed by the grid).
     */
    public List<Window> windowsFor(Store store, LocalDate date, V2ServiceType type, int autoCareDurationHours) {
        Optional<StoreHours> hours = StoreCatalogV2.effectiveHours(store, date);
        if (hours.isEmpty()) {
            return List.of(); // full-day closure: nothing fits
        }
        int duration = durationHours(type, autoCareDurationHours);
        List<Window> windows = new ArrayList<>();
        for (int hour : startHours(type, date, duration)) {
            LocalTime start = LocalTime.of(hour, 0);
            LocalTime end = start.plusHours(duration);
            if (!hours.get().contains(start, end)) {
                continue; // entire-window containment (R-6d)
            }
            windows.add(new Window(new WindowId(store.storeId4(), date, type, start), start, end));
        }
        return windows;
    }

    /**
     * Existence only — grid membership plus the type envelope, independent of
     * any store's hours. False is the 404 half of the §3 split.
     */
    public boolean exists(WindowId id, int autoCareDurationHours) {
        if (id.start().getMinute() != 0) {
            return false;
        }
        int duration = durationHours(id.serviceType(), autoCareDurationHours);
        return startHours(id.serviceType(), id.date(), duration).contains(id.start().getHour());
    }

    /** The full §3 verdict for one addressed window at its store. */
    public Verdict verdict(Store store, WindowId id, int autoCareDurationHours) {
        if (!store.storeId4().equals(id.storeId4()) || !exists(id, autoCareDurationHours)) {
            return Verdict.NOT_FOUND;
        }
        int duration = durationHours(id.serviceType(), autoCareDurationHours);
        return StoreCatalogV2.effectiveHours(store, id.date())
                .filter(hours -> hours.contains(id.start(), id.start().plusHours(duration)))
                .map(hours -> Verdict.EXISTS)
                .orElse(Verdict.STORE_CLOSED);
    }

    /**
     * The last instant at which the window may still be booked (inclusive),
     * per-type lead in the store's zone: DELIVERY/PICKUP keep the frozen v1
     * policy figures; DRONE start − 30 min; RX start − 4 h; ON_DEMAND is
     * end-based (end − 30 min, orderable from 00:00, R-10c); AUTO_CARE
     * start − 1 h regardless of duration (R-11d).
     */
    public ZonedDateTime cutoffAt(Window window, ZoneId zone) {
        ZonedDateTime start = ZonedDateTime.of(window.id().date(), window.start(), zone);
        return switch (window.id().serviceType()) {
            case DELIVERY -> start.minus(policy.cutoffFor(ServiceType.DELIVERY));
            case PICKUP -> start.minus(policy.cutoffFor(ServiceType.PICKUP));
            case DRONE_DELIVERY -> start.minus(DRONE_CUTOFF_LEAD);
            case RX_DELIVERY -> start.minus(RX_CUTOFF_LEAD);
            case ON_DEMAND -> ZonedDateTime.of(window.id().date(), window.end(), zone).minus(ON_DEMAND_END_LEAD);
            case AUTO_CARE -> start.minus(AUTO_CARE_CUTOFF_LEAD);
        };
    }

    /**
     * Per-window booking cap C (R-7d). The v1 pair reads the frozen ledger
     * policy (3, flash 08:00 = 1); AUTO_CARE has no window cap by design
     * (C = P, R-11c) and must not ask.
     */
    public int bookingCapFor(V2ServiceType type, int startHour) {
        return switch (type) {
            case DELIVERY, PICKUP -> policy.capacityFor(startHour);
            case DRONE_DELIVERY -> DRONE_DELIVERY_CAP;
            case RX_DELIVERY -> RX_DELIVERY_CAP;
            case ON_DEMAND -> ON_DEMAND_CAP;
            case AUTO_CARE -> throw new IllegalArgumentException("AUTO_CARE capacity is pool-derived (C = P)");
        };
    }

    private int durationHours(V2ServiceType type, int autoCareDurationHours) {
        return switch (type) {
            case DELIVERY, PICKUP, DRONE_DELIVERY, RX_DELIVERY -> 1;
            case ON_DEMAND -> 2;
            case AUTO_CARE -> autoCareDurationHours;
        };
    }

    /** The type's grid start hours on the date (envelope applied), ignoring store hours. */
    private List<Integer> startHours(V2ServiceType type, LocalDate date, int duration) {
        int first = policy.firstSlotHour();
        int gridEnd = policy.lastSlotHour();
        return switch (type) {
            case DELIVERY, PICKUP -> rangeClosed(first, gridEnd);
            case RX_DELIVERY -> rangeClosed(first, gridEnd - 1);
            case DRONE_DELIVERY -> rangeClosed(
                    Math.max(first, TwilightTable.dawnHour(date.getMonth())),
                    Math.min(DRONE_CURFEW_END_HOUR, TwilightTable.duskHour(date.getMonth())) - 1);
            case ON_DEMAND -> {
                List<Integer> evens = new ArrayList<>();
                for (int hour = first; hour + 2 <= gridEnd; hour += 2) {
                    evens.add(hour);
                }
                yield evens;
            }
            case AUTO_CARE -> rangeClosed(first, gridEnd - duration);
        };
    }

    private static List<Integer> rangeClosed(int from, int toInclusive) {
        List<Integer> hours = new ArrayList<>();
        for (int hour = from; hour <= toInclusive; hour++) {
            hours.add(hour);
        }
        return hours;
    }
}
