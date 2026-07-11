package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface CapacitySnapshotRepository extends JpaRepository<CapacitySnapshotEntity, String> {

    /** The R-15c day listing: surviving snapshots only, seq ascending. */
    List<CapacitySnapshotEntity> findByStoreIdAndDateOrderBySeqAsc(String storeId, LocalDate date);

    /**
     * R-15d retention, applied in the same transaction that inserted seq S:
     * everything at or below {@code S − retention} goes; the newest 20
     * survive and evicted ids answer 404 forever. Seq is never renumbered.
     */
    @Modifying
    @Query("DELETE FROM CapacitySnapshotEntity s "
            + "WHERE s.storeId = :storeId AND s.date = :date AND s.seq <= :maxEvictedSeq")
    int applyRetention(@Param("storeId") String storeId, @Param("date") LocalDate date,
                       @Param("maxEvictedSeq") int maxEvictedSeq);
}
