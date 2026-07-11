package dev.freshslot.service.persistence.v2;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * One store catalog row (PRD 6 R-6a) with its capability and served-ZIP
 * element collections. The timezone is deliberately not a column — it is
 * derived from the store's ZIP at runtime, one source of truth. Seeded
 * idempotently at startup; config changes update in place.
 */
@Entity
@Table(name = "stores")
public class StoreEntity {

    @Id
    @Column(name = "store_id", length = 16)
    private String storeId;

    /** R-6c's lowest-id tiebreak sorts on this, not on the string id. */
    @Column(name = "numeric_id", nullable = false)
    private int numericId;

    @Column(length = 64, nullable = false)
    private String name;

    @Column(length = 5, nullable = false)
    private String zip;

    @Column(nullable = false, precision = 8, scale = 4)
    private BigDecimal lat;

    @Column(nullable = false, precision = 9, scale = 4)
    private BigDecimal lon;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "store_capabilities", joinColumns = @JoinColumn(name = "store_id"))
    @Column(name = "service_type", length = 16, nullable = false)
    private Set<String> capabilities = new LinkedHashSet<>();

    // Resolve is by customer ZIP first, hence the index (TECH-SPEC §4.1).
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "store_served_zips", joinColumns = @JoinColumn(name = "store_id"),
            indexes = @Index(name = "idx_served_zip", columnList = "zip"))
    @Column(name = "zip", length = 5, nullable = false)
    private Set<String> servedZips = new LinkedHashSet<>();

    protected StoreEntity() {
    }

    public StoreEntity(String storeId, int numericId, String name, String zip,
                       BigDecimal lat, BigDecimal lon, Set<String> capabilities, Set<String> servedZips) {
        this.storeId = storeId;
        this.numericId = numericId;
        this.name = name;
        this.zip = zip;
        this.lat = lat;
        this.lon = lon;
        this.capabilities = new LinkedHashSet<>(capabilities);
        this.servedZips = new LinkedHashSet<>(servedZips);
    }

    public String storeId() {
        return storeId;
    }

    public int numericId() {
        return numericId;
    }

    public String name() {
        return name;
    }

    public String zip() {
        return zip;
    }

    public BigDecimal lat() {
        return lat;
    }

    public BigDecimal lon() {
        return lon;
    }

    public Set<String> capabilities() {
        return capabilities;
    }

    public Set<String> servedZips() {
        return servedZips;
    }

    /** Whether this row already matches the seed values (restart no-op check). */
    public boolean matches(StoreEntity seed) {
        return numericId == seed.numericId
                && name.equals(seed.name)
                && zip.equals(seed.zip)
                && lat.compareTo(seed.lat) == 0
                && lon.compareTo(seed.lon) == 0
                && capabilities.equals(seed.capabilities)
                && servedZips.equals(seed.servedZips);
    }

    /** Applies changed seed/config values in place (SEED-DATA §1). */
    public void updateTo(StoreEntity seed) {
        this.numericId = seed.numericId;
        this.name = seed.name;
        this.zip = seed.zip;
        this.lat = seed.lat;
        this.lon = seed.lon;
        this.capabilities.clear();
        this.capabilities.addAll(seed.capabilities);
        this.servedZips.clear();
        this.servedZips.addAll(seed.servedZips);
    }
}
