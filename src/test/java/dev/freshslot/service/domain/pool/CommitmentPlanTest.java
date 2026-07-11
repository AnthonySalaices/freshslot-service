package dev.freshslot.service.domain.pool;

import dev.freshslot.service.domain.pool.CommitmentPlan.PoolHour;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowId;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.SortedMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-7c's commitment arithmetic as executable facts: per-type covered hours
 * plus turnaround, the AC-7.6 grid clipping, and the §5.2 merged delta map
 * whose overlapping hours net to zero.
 */
class CommitmentPlanTest {

    private static final LocalDate DATE = LocalDate.of(2026, 7, 15);
    private static final int GRID_END = 20;

    private static CommitmentPlan plan(V2ServiceType type, int startHour, int autoCareDuration) {
        WindowId id = new WindowId("0460", DATE, type, LocalTime.of(startHour, 0));
        return CommitmentPlan.forBooking(id, autoCareDuration, GRID_END).orElse(null);
    }

    // --- per-type hours, turnaround included ---

    @Test
    void droneCommitsFlightHourPlusRecharge() {
        assertEquals(List.of(10, 11), plan(V2ServiceType.DRONE_DELIVERY, 10, 1).hours());
        assertEquals(PoolType.DRONE, plan(V2ServiceType.DRONE_DELIVERY, 10, 1).poolType());
    }

    @Test
    void rxCommitsExactlyItsOwnHour() {
        assertEquals(List.of(14), plan(V2ServiceType.RX_DELIVERY, 14, 1).hours());
        assertEquals(PoolType.PHARMACIST, plan(V2ServiceType.RX_DELIVERY, 14, 1).poolType());
    }

    @Test
    void onDemandCommitsBothWindowHoursPlusReturnLeg() {
        assertEquals(List.of(10, 11, 12), plan(V2ServiceType.ON_DEMAND, 10, 1).hours());
    }

    @Test
    void autoCareCommitsEveryCoveredHourNoTurnaround() {
        assertEquals(List.of(17, 18, 19), plan(V2ServiceType.AUTO_CARE, 17, 3).hours()); // FULL_DETAIL
        assertEquals(List.of(10, 11), plan(V2ServiceType.AUTO_CARE, 10, 2).hours());     // BRAKE_SERVICE
    }

    @Test
    void v1PairCommitsNoPoolHoursAtAll() {
        assertNull(plan(V2ServiceType.DELIVERY, 10, 1));
        assertNull(plan(V2ServiceType.PICKUP, 10, 1));
    }

    // --- AC-7.6: turnaround clipping at the grid end ---

    @Test
    void turnaroundFallingAtTwentyCommitsNothing() {
        assertEquals(List.of(19), plan(V2ServiceType.DRONE_DELIVERY, 19, 1).hours());
        assertEquals(List.of(18, 19), plan(V2ServiceType.ON_DEMAND, 18, 1).hours());
    }

    // --- §5.2: the merged reschedule delta map ---

    @Test
    void overlappingRescheduleHoursNetToZeroAndTouchNothing() {
        // BRAKE_SERVICE 10:00 → 11:00: hour 11 belongs to both plans.
        SortedMap<PoolHour, Integer> deltas = CommitmentPlan.merged(
                plan(V2ServiceType.AUTO_CARE, 11, 2), plan(V2ServiceType.AUTO_CARE, 10, 2));
        assertEquals(2, deltas.size());
        assertEquals(-1, deltas.get(new PoolHour("store-0460", DATE, PoolType.BAY, 10)));
        assertEquals(+1, deltas.get(new PoolHour("store-0460", DATE, PoolType.BAY, 12)));
    }

    @Test
    void mergedMapWalksInAscendingPrimaryKeyOrder() {
        // A cross-date drone move: every key of the merged map must ascend by
        // (store, date, poolType, hour) — the §5.3 canonical lock order.
        WindowId later = new WindowId("0460", DATE.plusDays(1), V2ServiceType.DRONE_DELIVERY,
                LocalTime.of(9, 0));
        SortedMap<PoolHour, Integer> deltas = CommitmentPlan.merged(
                CommitmentPlan.forBooking(later, 1, GRID_END).orElseThrow(),
                plan(V2ServiceType.DRONE_DELIVERY, 15, 1));
        List<PoolHour> keys = List.copyOf(deltas.keySet());
        for (int i = 1; i < keys.size(); i++) {
            assertTrue(keys.get(i - 1).compareTo(keys.get(i)) < 0);
        }
        assertEquals(4, deltas.size()); // release 15,16; consume 9,10 next day
        assertEquals(-1, deltas.get(new PoolHour("store-0460", DATE, PoolType.DRONE, 15)));
        assertEquals(+1, deltas.get(new PoolHour("store-0460", DATE.plusDays(1), PoolType.DRONE, 9)));
    }

    @Test
    void sameWindowMergeTouchesNothing() {
        assertTrue(CommitmentPlan.merged(
                plan(V2ServiceType.ON_DEMAND, 10, 1), plan(V2ServiceType.ON_DEMAND, 10, 1)).isEmpty());
    }
}
