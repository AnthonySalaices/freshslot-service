package dev.freshslot.service.domain.v2;

/**
 * The ON_DEMAND surge step function of PRD 10 R-10e, evaluated by integer
 * cross-multiplication only — no floating point, so the 50%/75% boundaries
 * land exactly for any configured pool size. This work package returns the
 * tier INDEX (0, 1, 2); the dollar mapping (0/200/500 cents) binds in the
 * PRD 14 fee schedule. {@code U ≥ P} is not a surge tier at all — the window
 * is unsellable and the pool guard answers POOL_EXHAUSTED.
 */
public final class SurgeSchedule {

    private SurgeSchedule() {
    }

    /**
     * The surge tier for utilization {@code committed / poolSize}, inclusive
     * lower bounds: tier 0 below 50%, tier 1 at [50%, 75%), tier 2 at
     * [75%, 100%). Callers must gate {@code committed >= poolSize} (pool
     * exhaustion) before quoting.
     */
    public static int tierIndex(int committed, int poolSize) {
        if (committed >= poolSize) {
            throw new IllegalArgumentException(
                    "No surge tier at full utilization: " + committed + "/" + poolSize);
        }
        if (4 * committed >= 3 * poolSize) {
            return 2; // 75% ≤ u < 100%
        }
        if (2 * committed >= poolSize) {
            return 1; // 50% ≤ u < 75%
        }
        return 0;     // u < 50%
    }
}
