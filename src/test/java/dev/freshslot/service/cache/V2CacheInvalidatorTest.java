package dev.freshslot.service.cache;

import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.V2ServiceType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The R-16d eviction-key computation as executable facts: which keys each
 * event class removes, which survive, and the epoch guard that keeps a
 * mid-mutation read from re-populating a just-evicted key (R-16e bound 1).
 */
class V2CacheInvalidatorTest {

    private static final LocalDate JUL15 = LocalDate.of(2026, 7, 15);
    private static final LocalDate JUL16 = LocalDate.of(2026, 7, 16);

    private final V2Caches caches = new V2Caches(30, 300, 10000, false);
    private final V2CacheInvalidator invalidator = new V2CacheInvalidator(caches);

    private void warm(String storeId, LocalDate date, V2ServiceType type, CustomerTier tier,
                      String serviceCode) {
        caches.availability().put(
                V2Caches.availabilityKey(storeId, date, type, tier, serviceCode), "warm");
    }

    private boolean present(String storeId, LocalDate date, V2ServiceType type, CustomerTier tier,
                            String serviceCode) {
        return caches.availability().getIfPresent(
                V2Caches.availabilityKey(storeId, date, type, tier, serviceCode)) != null;
    }

    @Test
    void keyIsStoreDateTypeTierAndServiceCodeWithDashPlaceholder() {
        assertEquals("store-0460|2026-07-15|RX_DELIVERY|STANDARD|-",
                V2Caches.availabilityKey("store-0460", JUL15, V2ServiceType.RX_DELIVERY,
                        CustomerTier.STANDARD, null));
        assertEquals("store-0460|2026-07-15|AUTO_CARE|PREMIUM|FULL_DETAIL",
                V2Caches.availabilityKey("store-0460", JUL15, V2ServiceType.AUTO_CARE,
                        CustomerTier.PREMIUM, "FULL_DETAIL"));
    }

    @Test
    void mutationEvictsEveryTierAndServiceCodeOfItsScopeOnly() {
        warm("store-0460", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null);
        warm("store-0460", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.PREMIUM, "FULL_DETAIL");
        warm("store-0460", JUL15, V2ServiceType.RX_DELIVERY, CustomerTier.STANDARD, null); // other type
        warm("store-0460", JUL16, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null);   // other date
        warm("store-0785", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null);   // other store

        invalidator.evictAvailability("store-0460", JUL15, V2ServiceType.AUTO_CARE);

        // The full-key eviction includes all tiers (`*`) so a STANDARD booking
        // can never strand a stale PREMIUM quote (PRD 16 §5).
        assertEquals(false, present("store-0460", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null));
        assertEquals(false, present("store-0460", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.PREMIUM, "FULL_DETAIL"));
        assertEquals(true, present("store-0460", JUL15, V2ServiceType.RX_DELIVERY, CustomerTier.STANDARD, null));
        assertEquals(true, present("store-0460", JUL16, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null));
        assertEquals(true, present("store-0785", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null));
    }

    @Test
    void weatherChangeEvictsTheStoresDroneKeysAcrossDatesOnly() {
        warm("store-0202", JUL15, V2ServiceType.DRONE_DELIVERY, CustomerTier.STANDARD, null);
        warm("store-0202", JUL16, V2ServiceType.DRONE_DELIVERY, CustomerTier.PREMIUM, null);
        warm("store-0202", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null); // survives
        warm("store-0460", JUL15, V2ServiceType.DRONE_DELIVERY, CustomerTier.STANDARD, null); // other store

        invalidator.evictDroneAvailability("store-0202");

        assertEquals(false, present("store-0202", JUL15, V2ServiceType.DRONE_DELIVERY, CustomerTier.STANDARD, null));
        assertEquals(false, present("store-0202", JUL16, V2ServiceType.DRONE_DELIVERY, CustomerTier.PREMIUM, null));
        assertEquals(true, present("store-0202", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null));
        assertEquals(true, present("store-0460", JUL15, V2ServiceType.DRONE_DELIVERY, CustomerTier.STANDARD, null));
    }

    @Test
    void storeConfigChangeEvictsCatalogResolveAndEveryAvailabilityKey() {
        Store store = new Store("store-0460", 460, "Chicago Loop", "60601",
                new BigDecimal("41.8858"), new BigDecimal("-87.6229"),
                Set.of(V2ServiceType.values()), List.of("60601", "60606"), Map.of(), Map.of());
        caches.catalog().put(V2Caches.CATALOG_ALL, List.of(store));
        caches.resolve().put(V2Caches.resolveKey("60606", V2ServiceType.AUTO_CARE), "store-0460");
        caches.resolve().put(V2Caches.resolveKey("10001", V2ServiceType.PICKUP), "store-0101");
        warm("store-0460", JUL15, V2ServiceType.RX_DELIVERY, CustomerTier.STANDARD, null);
        warm("store-0785", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null);

        invalidator.evictStoreConfig(store);

        assertNull(caches.catalog().getIfPresent(V2Caches.CATALOG_ALL));
        assertNull(caches.resolve().getIfPresent(V2Caches.resolveKey("60606", V2ServiceType.AUTO_CARE)));
        assertNotNull(caches.resolve().getIfPresent(V2Caches.resolveKey("10001", V2ServiceType.PICKUP)));
        assertEquals(false, present("store-0460", JUL15, V2ServiceType.RX_DELIVERY, CustomerTier.STANDARD, null));
        assertEquals(true, present("store-0785", JUL15, V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, null));
    }

    @Test
    void epochGuardRefusesAPutThatStraddledAnEviction() {
        String key = V2Caches.availabilityKey("store-0460", JUL15, V2ServiceType.RX_DELIVERY,
                CustomerTier.STANDARD, null);
        long epoch = caches.availabilityEpochNow();
        // A booking commits and evicts while this "read" was computing…
        invalidator.evictAvailability("store-0460", JUL15, V2ServiceType.RX_DELIVERY);
        caches.putAvailabilityIfCurrent(key, "stale", epoch);
        // …so the stale value must not have been cached (R-16e bound 1).
        assertNull(caches.availability().getIfPresent(key));

        // A put with no intervening eviction lands normally.
        long fresh = caches.availabilityEpochNow();
        caches.putAvailabilityIfCurrent(key, "fresh", fresh);
        assertEquals("fresh", caches.availability().getIfPresent(key));
    }
}
