package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.Objects;

/**
 * Per-(store, date) churn bookkeeping (TECH-SPEC §4.10): the R-15b every-25
 * mutation counter and the snapshot seq allocator. {@code mutations} moves
 * only through the G15 conditional pair on {@link StoreDateMetaRepository} —
 * increment, then the claim that elects exactly one transaction per threshold
 * crossing; {@code lastSeq} climbs monotonically and NEVER resets (R-15d),
 * so evicted history leaves visible seq gaps. This row is deliberately the
 * LAST lock in the §5.3 canonical order: the counter serializes booking tails
 * on the least-contended resource.
 */
@Entity
@Table(name = "store_date_meta")
@IdClass(StoreDateMetaEntity.Key.class)
public class StoreDateMetaEntity {

    @Id
    @Column(name = "store_id", length = 16)
    private String storeId;

    @Id
    @Column(name = "date")
    private LocalDate date;

    @Column(nullable = false)
    private int mutations;

    @Column(name = "last_seq", nullable = false)
    private int lastSeq;

    protected StoreDateMetaEntity() {
    }

    public String storeId() {
        return storeId;
    }

    public LocalDate date() {
        return date;
    }

    public int mutations() {
        return mutations;
    }

    public int lastSeq() {
        return lastSeq;
    }

    public static class Key implements Serializable {

        private String storeId;
        private LocalDate date;

        protected Key() {
        }

        public Key(String storeId, LocalDate date) {
            this.storeId = storeId;
            this.date = date;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key
                    && Objects.equals(storeId, key.storeId)
                    && Objects.equals(date, key.date);
        }

        @Override
        public int hashCode() {
            return Objects.hash(storeId, date);
        }
    }
}
