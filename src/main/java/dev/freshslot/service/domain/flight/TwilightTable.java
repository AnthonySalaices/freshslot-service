package dev.freshslot.service.domain.flight;

import java.time.Month;

/**
 * The fixed civil-twilight table of PRD 8 R-8d: whole hours, store-local
 * clock, identical for all stores — no live astronomy, ever, so QA can pin the
 * sky the way it pins the clock. Together with the 19:00 FAA curfew this
 * defines the DRONE_DELIVERY window envelope:
 * {@code start ≥ max(08:00, dawn(month))} and {@code end ≤ min(19:00, dusk(month))}.
 */
public final class TwilightTable {

    //                                         Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec
    private static final int[] DAWN_HOUR = {8, 7, 7, 6, 6, 5, 5, 6, 6, 7, 7, 8};
    private static final int[] DUSK_HOUR = {17, 18, 19, 20, 20, 21, 21, 20, 19, 19, 18, 17};

    private TwilightTable() {
    }

    public static int dawnHour(Month month) {
        return DAWN_HOUR[month.getValue() - 1];
    }

    public static int duskHour(Month month) {
        return DUSK_HOUR[month.getValue() - 1];
    }
}
