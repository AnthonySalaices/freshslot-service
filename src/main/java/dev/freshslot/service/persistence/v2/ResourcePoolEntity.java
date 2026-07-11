package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.util.Objects;

/**
 * Pool size configuration per (store, poolType) — PRD 7 R-7f. Pools are
 * per-(store, date, poolType) in the model; this table is the size
 * <em>configuration</em>, uniform across dates, and the per-date
 * {@code pool_hours} ledger (a later work package) is the materialization.
 * A capability with no row here is a size-0 pool: every window of that type
 * answers POOL_EXHAUSTED, never SERVICE_NOT_OFFERED.
 */
@Entity
@Table(name = "resource_pools")
@IdClass(ResourcePoolEntity.Key.class)
public class ResourcePoolEntity {

    @Id
    @Column(name = "store_id", length = 16)
    private String storeId;

    @Id
    @Column(name = "pool_type", length = 12)
    private String poolType;

    @Column(nullable = false)
    private int size;

    protected ResourcePoolEntity() {
    }

    public ResourcePoolEntity(String storeId, String poolType, int size) {
        this.storeId = storeId;
        this.poolType = poolType;
        this.size = size;
    }

    public String storeId() {
        return storeId;
    }

    public String poolType() {
        return poolType;
    }

    public int size() {
        return size;
    }

    /** Applies a changed configured size in place (SEED-DATA §1). */
    public void resizeTo(int size) {
        this.size = size;
    }

    public static class Key implements Serializable {

        private String storeId;
        private String poolType;

        protected Key() {
        }

        public Key(String storeId, String poolType) {
            this.storeId = storeId;
            this.poolType = poolType;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && Objects.equals(storeId, other.storeId)
                    && Objects.equals(poolType, other.poolType);
        }

        @Override
        public int hashCode() {
            return Objects.hash(storeId, poolType);
        }
    }
}
