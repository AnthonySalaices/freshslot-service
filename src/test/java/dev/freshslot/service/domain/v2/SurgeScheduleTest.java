package dev.freshslot.service.domain.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * AC-10.4's exact surge thresholds, both the seeded P = 6 and the
 * config-overridden P = 4 boundary landings — integer cross-multiplication,
 * no floats.
 */
class SurgeScheduleTest {

    @Test
    void seededPoolOfSixWalksTheExactBoundaries() {
        assertEquals(0, SurgeSchedule.tierIndex(0, 6));
        assertEquals(0, SurgeSchedule.tierIndex(2, 6)); // 2·2 < 6
        assertEquals(1, SurgeSchedule.tierIndex(3, 6)); // 2·3 ≥ 6, 4·3 < 18
        assertEquals(1, SurgeSchedule.tierIndex(4, 6)); // 4·4 < 18
        assertEquals(2, SurgeSchedule.tierIndex(5, 6)); // 4·5 ≥ 18, 5 < 6
    }

    @Test
    void overriddenPoolOfFourLandsBothBoundariesExactly() {
        assertEquals(1, SurgeSchedule.tierIndex(2, 4)); // 2·2 ≥ 4
        assertEquals(2, SurgeSchedule.tierIndex(3, 4)); // 4·3 ≥ 12
        assertEquals(0, SurgeSchedule.tierIndex(1, 4)); // 2·1 < 4
    }

    @Test
    void fullUtilizationIsNotASurgeTier() {
        // U ≥ P is POOL_EXHAUSTED territory — the guard's verdict, never a quote.
        assertThrows(IllegalArgumentException.class, () -> SurgeSchedule.tierIndex(6, 6));
    }
}
