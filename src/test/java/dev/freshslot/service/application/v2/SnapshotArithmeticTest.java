package dev.freshslot.service.application.v2;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The pure PRD 15 pieces: the R-15a snapshot identity and the R-15d
 * retention window — seq keeps climbing, the newest 20 survive, eviction
 * never renumbers (AC-15.4's "after 21 snapshots the list holds seqs 2–21").
 */
class SnapshotArithmeticTest {

    private static final LocalDate JUL15 = LocalDate.of(2026, 7, 15);

    @Test
    void snapshotIdIsSnapStoreId4BasicDateSeq() {
        assertEquals("snap-0460-20260715-3", SnapshotService.snapshotId("0460", JUL15, 3));
        assertEquals("snap-0101-20261224-21", SnapshotService.snapshotId("0101",
                LocalDate.of(2026, 12, 24), 21));
    }

    @Test
    void retentionKeepsTheNewestTwentyWithoutRenumbering() {
        // Inserting seq 1..20 evicts nothing (cut at or below 0).
        assertEquals(0, SnapshotService.newestEvictedSeq(20, 20));
        // The 21st evicts exactly seq 1: survivors are 2..21.
        assertEquals(1, SnapshotService.newestEvictedSeq(21, 20));
        // The 22nd evicts seq 2: survivors are 3..22 — gaps stay visible.
        assertEquals(2, SnapshotService.newestEvictedSeq(22, 20));
    }
}
