package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.time.LocalDate;

/**
 * One immutable capacity snapshot (TECH-SPEC §4.10, PRD 15): the full
 * point-in-time document for a (store, date), serialized EXACTLY ONCE at
 * creation and stored as a CLOB — every later read serves the stored bytes
 * verbatim, so immutability and byte-identity (AC-15.5) hold by construction,
 * not by discipline. Rows are written only by {@code SnapshotService} inside
 * the transaction that claimed the seq; retention deletes whole rows and
 * never renumbers (R-15d).
 */
@Entity
@Table(name = "capacity_snapshots",
        uniqueConstraints = @UniqueConstraint(name = "uq_snap_store_date_seq",
                columnNames = {"store_id", "date", "seq"}),
        indexes = @Index(name = "idx_snap_store_date", columnList = "store_id, date"))
public class CapacitySnapshotEntity {

    @Id
    @Column(name = "snapshot_id", length = 48)
    private String snapshotId;

    @Column(name = "store_id", nullable = false, length = 16)
    private String storeId;

    @Column(name = "date", nullable = false)
    private LocalDate date;

    @Column(nullable = false)
    private int seq;

    @Column(name = "taken_at", nullable = false)
    private Instant takenAt;

    /** ON_DEMAND_REQUEST | MUTATION_THRESHOLD (R-15a). */
    @Column(name = "trigger_kind", nullable = false, length = 24)
    private String triggerKind;

    /** The document JSON, serialized once, immutable — served byte-identical forever. */
    @Lob
    @Column(nullable = false)
    private String document;

    protected CapacitySnapshotEntity() {
    }

    public CapacitySnapshotEntity(String snapshotId, String storeId, LocalDate date, int seq,
                                  Instant takenAt, String triggerKind, String document) {
        this.snapshotId = snapshotId;
        this.storeId = storeId;
        this.date = date;
        this.seq = seq;
        this.takenAt = takenAt;
        this.triggerKind = triggerKind;
        this.document = document;
    }

    public String snapshotId() {
        return snapshotId;
    }

    public String storeId() {
        return storeId;
    }

    public LocalDate date() {
        return date;
    }

    public int seq() {
        return seq;
    }

    public Instant takenAt() {
        return takenAt;
    }

    public String triggerKind() {
        return triggerKind;
    }

    public String document() {
        return document;
    }
}
