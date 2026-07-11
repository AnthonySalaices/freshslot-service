package dev.freshslot.service.domain.pool;

import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowId;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * One booking's pool unit-commitments (PRD 7 R-7c), pure domain: 1 unit of the
 * type's pool for every hour the window covers, plus the type's turnaround
 * hour immediately after, clipped to the pool-hour domain — a turnaround
 * falling at/after the grid end commits nothing (AC-7.6).
 *
 * <p>Reschedules merge a source-release and a target-consume plan into ONE
 * delta map keyed by the {@code pool_hours} primary key (TECH-SPEC §5.2):
 * overlapping hours net to 0 and touch nothing, and the map's natural
 * ascending-PK order is the canonical lock order (§5.3) — the single sorted
 * pass is what makes two opposing reschedules deadlock-free.
 */
public record CommitmentPlan(String storeId, LocalDate date, PoolType poolType, List<Integer> hours) {

    public CommitmentPlan {
        hours = List.copyOf(hours);
    }

    /**
     * The plan for one booking, empty for the ungated v1 pair. {@code gridEndHour}
     * is the exclusive end of the pool-hour domain (DR-1: hours {first..end−1};
     * 20 with shipped policy); AUTO_CARE duration comes from the service menu
     * and is ignored for every other type.
     */
    public static Optional<CommitmentPlan> forBooking(WindowId window, int autoCareDurationHours,
                                                      int gridEndHour) {
        V2ServiceType type = window.serviceType();
        Optional<PoolType> pool = PoolPolicy.gatingPoolFor(type);
        if (pool.isEmpty()) {
            return Optional.empty();
        }
        int covered = switch (type) {
            case ON_DEMAND -> 2;
            case AUTO_CARE -> autoCareDurationHours;
            default -> 1;
        };
        List<Integer> hours = new ArrayList<>();
        int start = window.start().getHour();
        int last = start + covered - 1 + PoolPolicy.turnaroundHours(type);
        for (int hour = start; hour <= last && hour < gridEndHour; hour++) {
            hours.add(hour); // upper clip only: turnarounds extend forward (R-7c)
        }
        return Optional.of(new CommitmentPlan(window.storeId(), window.date(), pool.get(), hours));
    }

    /** One {@code pool_hours} primary key; natural order IS the §5.3 canonical lock order. */
    public record PoolHour(String storeId, LocalDate date, PoolType poolType, int hour)
            implements Comparable<PoolHour> {

        @Override
        public int compareTo(PoolHour other) {
            int byStore = storeId.compareTo(other.storeId);
            if (byStore != 0) {
                return byStore;
            }
            int byDate = date.compareTo(other.date);
            if (byDate != 0) {
                return byDate;
            }
            int byPool = poolType.name().compareTo(other.poolType.name());
            if (byPool != 0) {
                return byPool;
            }
            return Integer.compare(hour, other.hour);
        }
    }

    /** This plan as +1 deltas, PK-ascending. */
    public SortedMap<PoolHour, Integer> consumeDeltas() {
        return deltas(+1);
    }

    /** This plan as −1 deltas, PK-ascending. */
    public SortedMap<PoolHour, Integer> releaseDeltas() {
        return deltas(-1);
    }

    private SortedMap<PoolHour, Integer> deltas(int unit) {
        SortedMap<PoolHour, Integer> deltas = new TreeMap<>();
        for (int hour : hours) {
            deltas.put(new PoolHour(storeId, date, poolType, hour), unit);
        }
        return deltas;
    }

    /**
     * The §5.2 reschedule merge: target consumed, source released, in one map —
     * hours committed by both plans net to 0 and are dropped, so moving
     * BRAKE_SERVICE 10:00→11:00 touches only hours 10 (−1) and 12 (+1).
     * Either side may be null (the v1 pair commits no pool hours).
     */
    public static SortedMap<PoolHour, Integer> merged(CommitmentPlan consume, CommitmentPlan release) {
        SortedMap<PoolHour, Integer> deltas = new TreeMap<>();
        if (consume != null) {
            deltas.putAll(consume.consumeDeltas());
        }
        if (release != null) {
            release.releaseDeltas().forEach((key, delta) ->
                    deltas.merge(key, delta, Integer::sum));
        }
        deltas.values().removeIf(delta -> delta == 0);
        return deltas;
    }
}
