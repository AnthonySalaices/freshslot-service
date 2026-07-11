package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.pool.CommitmentPlan;
import dev.freshslot.service.domain.pool.CommitmentPlan.PoolHour;
import dev.freshslot.service.domain.pool.PoolType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The §9 single-pass arithmetic: the freeing release, the reschedule target
 * and the promotion re-consume merge into ONE PK-ascending delta map. Hours
 * the release frees and the promotion re-takes must net to ZERO — that
 * netting is exactly why the freed unit is never observable to the open
 * market (AC-13.2) and why the pass cannot deadlock (§5.3).
 */
class WaitlistDeltaTest {

    private static final LocalDate DATE = LocalDate.of(2026, 7, 15);

    private static CommitmentPlan plan(int... hours) {
        List<Integer> list = new java.util.ArrayList<>();
        for (int hour : hours) {
            list.add(hour);
        }
        return new CommitmentPlan("store-0460", DATE, PoolType.DRONE, list);
    }

    private static PoolHour at(int hour) {
        return new PoolHour("store-0460", DATE, PoolType.DRONE, hour);
    }

    @Test
    void samWindowPromotionNetsToNothing() {
        // Cancel a 10:00 drone (hours 10, 11 freed), promote the same window:
        // every hour nets 0 — remaining never observably rises.
        SortedMap<PoolHour, Integer> deltas = new TreeMap<>();
        WaitlistService.mergeInto(deltas, plan(10, 11).releaseDeltas());
        WaitlistService.mergeInto(deltas, plan(10, 11).consumeDeltas());
        deltas.values().removeIf(delta -> delta == 0);
        assertEquals(0, deltas.size());
    }

    @Test
    void coupledHourPromotionTouchesOnlyTheDifference() {
        // Freed 10:00 (hours 10, 11); promoted neighbor 11:00 (hours 11, 12):
        // the shared hour 11 nets 0, so only 10 (−1) and 12 (+1) move.
        SortedMap<PoolHour, Integer> deltas = new TreeMap<>();
        WaitlistService.mergeInto(deltas, plan(10, 11).releaseDeltas());
        WaitlistService.mergeInto(deltas, plan(11, 12).consumeDeltas());
        deltas.values().removeIf(delta -> delta == 0);
        assertEquals(2, deltas.size());
        assertEquals(-1, deltas.get(at(10)));
        assertEquals(+1, deltas.get(at(12)));
        assertEquals(at(10), deltas.firstKey()); // PK-ascending = the §5.3 lock order
    }

    @Test
    void rescheduleTargetAndPromotionMayStackOnOneHour() {
        // Reschedule 10:00→12:00 (source 10,11 released; target 12,13
        // consumed) while the freed hour 11 promotes the 11:00 window
        // (hours 11,12): hour 12 legitimately nets +2 — one unit for the
        // moved booking, one for the promotion — and each unit still passes
        // its own G3 guard in the apply loop.
        SortedMap<PoolHour, Integer> deltas = new TreeMap<>();
        WaitlistService.mergeInto(deltas, plan(10, 11).releaseDeltas());
        WaitlistService.mergeInto(deltas, plan(12, 13).consumeDeltas());
        WaitlistService.mergeInto(deltas, plan(11, 12).consumeDeltas());
        deltas.values().removeIf(delta -> delta == 0);
        assertEquals(-1, deltas.get(at(10)));
        assertEquals(null, deltas.get(at(11))); // −1 source + 1 promotion = untouched
        assertEquals(+2, deltas.get(at(12)));
        assertEquals(+1, deltas.get(at(13)));
    }
}
