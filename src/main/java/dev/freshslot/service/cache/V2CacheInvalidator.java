package dev.freshslot.service.cache;

import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.V2ServiceType;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * The exact R-16d invalidation map (TECH-SPEC §10.4), executed synchronously
 * — post-commit, pre-response — by whichever component owns the event:
 *
 * <ul>
 *   <li>every counted capacity mutation (v2 book/cancel/reschedule, hold
 *       create/confirm/delete/first-observed expiry, waitlist join/leave/
 *       promotion, and v1 mutations bridged per DR-2) →
 *       {@link #evictAvailability} for its (store, date, type), all tiers and
 *       serviceCodes — fired by the {@code MutationTracker}'s post-commit
 *       synchronization;</li>
 *   <li>a durable weather change → {@link #evictDroneAvailability}: the
 *       store's DRONE_DELIVERY keys only, every date — other types' entries
 *       survive (AC-16.7);</li>
 *   <li>a catalog/hours/pool config change → {@link #evictStoreConfig}. Seed
 *       reload happens only at startup (before any entry exists), so nothing
 *       triggers this at runtime today; the map row is implemented so a
 *       future config surface cannot forget it.</li>
 * </ul>
 *
 * <p>Prefix scans over {@code asMap().keySet()} are micro-seconds at the
 * 8 000-entry bound and run only on writes. Every eviction bumps the
 * availability epoch FIRST (see {@link V2Caches}) so a read that computed
 * against pre-event state can never re-populate a just-evicted key.
 */
@Component
public class V2CacheInvalidator {

    private final V2Caches caches;

    public V2CacheInvalidator(V2Caches caches) {
        this.caches = caches;
    }

    /** Rows 1–5 of the map: one (store, date, type), every tier and serviceCode variant. */
    public void evictAvailability(String storeId, LocalDate date, V2ServiceType serviceType) {
        caches.bumpAvailabilityEpoch();
        String prefix = storeId + "|" + date + "|" + serviceType + "|";
        caches.availability().asMap().keySet().removeIf(key -> key.startsWith(prefix));
    }

    /** The weather row: every DRONE_DELIVERY key of one store, all dates and tiers. */
    public void evictDroneAvailability(String storeId) {
        caches.bumpAvailabilityEpoch();
        String storePrefix = storeId + "|";
        String droneSegment = "|" + V2ServiceType.DRONE_DELIVERY + "|";
        caches.availability().asMap().keySet().removeIf(
                key -> key.startsWith(storePrefix) && key.contains(droneSegment));
    }

    /** The config row: the store's catalog + resolve keys and ALL its availability keys. */
    public void evictStoreConfig(Store store) {
        caches.bumpAvailabilityEpoch();
        String storePrefix = store.storeId() + "|";
        caches.availability().asMap().keySet().removeIf(key -> key.startsWith(storePrefix));
        caches.catalog().invalidate(V2Caches.CATALOG_ALL);
        for (String zip : store.servedZips()) {
            for (V2ServiceType type : V2ServiceType.values()) {
                caches.resolve().invalidate(V2Caches.resolveKey(zip, type));
            }
        }
    }
}
