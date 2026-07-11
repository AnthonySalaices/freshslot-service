package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One row per window ever waitlisted (TECH-SPEC §4.7): the G9 depth guard
 * ({@code active_count < depth}) and the monotonic FIFO sequence source
 * ({@code total_joined}) as a single conditionally-updated counter row. The
 * row is MERGE-created in the prepare phase, outside the join transaction,
 * exactly like every other ledger row.
 */
@Entity
@Table(name = "waitlist_windows")
public class WaitlistWindowEntity {

    @Id
    @Column(name = "window_id", length = 48)
    private String windowId;

    /** ACTIVE entries right now — the G9 depth guard operand. */
    @Column(name = "active_count", nullable = false)
    private int activeCount;

    /** Monotonic join counter; each join's {@code seq} — FIFO is ascending seq. */
    @Column(name = "total_joined", nullable = false)
    private long totalJoined;

    protected WaitlistWindowEntity() {
    }

    public String windowId() {
        return windowId;
    }

    public int activeCount() {
        return activeCount;
    }

    public long totalJoined() {
        return totalJoined;
    }
}
