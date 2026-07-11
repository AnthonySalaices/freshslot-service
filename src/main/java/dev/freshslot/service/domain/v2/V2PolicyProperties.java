package dev.freshslot.service.domain.v2;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

/**
 * The 2.0 seed/policy configuration, bound from {@code freshslot.v2.*} (see
 * application.yaml for the shipped values, which are the published contract —
 * SEED-DATA.md is the normative dataset). Ops may override per environment
 * without a code change; registered by {@code V2Config}, never by the frozen
 * application class.
 */
@ConfigurationProperties(prefix = "freshslot.v2")
public record V2PolicyProperties(
        List<StoreSeed> stores,
        Map<String, Integer> pools,
        List<HolidayOverrideSeed> holidayOverrides,
        List<AutoCareServiceSeed> autoCareMenu,
        List<Integer> surgeStepsCents,
        Map<String, Integer> fees,
        Integer holdTtlSeconds,
        Integer promotionTtlSeconds,
        Integer idempotencyTtlSeconds,
        Integer waitlistDepth,
        Integer snapshotMutationThreshold,
        Integer snapshotRetention,
        CacheSeed cache) {

    public V2PolicyProperties {
        stores = stores == null ? List.of() : List.copyOf(stores);
        pools = pools == null ? Map.of() : Map.copyOf(pools);
        holidayOverrides = holidayOverrides == null ? List.of() : List.copyOf(holidayOverrides);
        autoCareMenu = autoCareMenu == null ? List.of() : List.copyOf(autoCareMenu);
        surgeStepsCents = surgeStepsCents == null ? List.of() : List.copyOf(surgeStepsCents);
        fees = fees == null ? Map.of() : Map.copyOf(fees);
        // PRD 12/13/15/16 normative defaults: an environment that configures
        // nothing still ships the contract numbers (TECH-SPEC §13).
        holdTtlSeconds = holdTtlSeconds == null ? 600 : holdTtlSeconds;
        promotionTtlSeconds = promotionTtlSeconds == null ? 900 : promotionTtlSeconds;
        idempotencyTtlSeconds = idempotencyTtlSeconds == null ? 86400 : idempotencyTtlSeconds;
        waitlistDepth = waitlistDepth == null ? 10 : waitlistDepth;
        snapshotMutationThreshold = snapshotMutationThreshold == null ? 25 : snapshotMutationThreshold;
        snapshotRetention = snapshotRetention == null ? 20 : snapshotRetention;
        cache = cache == null ? new CacheSeed(null, null, null) : cache;
    }

    /** One R-6f catalog row. Capabilities are the FULL set, v1 pair included. */
    public record StoreSeed(
            String id,
            String name,
            String zip,
            BigDecimal lat,
            BigDecimal lon,
            List<String> capabilities,
            List<String> servedZips) {

        public StoreSeed {
            capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
            servedZips = servedZips == null ? List.of() : List.copyOf(servedZips);
        }
    }

    /**
     * One R-6f holiday override. {@code storeId} names one store, or the
     * literal {@code ALL} for every seeded store; {@code closed} overrides
     * the times, which are null on a full-day closure.
     */
    public record HolidayOverrideSeed(
            String storeId,
            LocalDate date,
            boolean closed,
            LocalTime open,
            LocalTime close) {
    }

    /** One R-11a service-menu row: whole-hour duration, price in integer cents. */
    public record AutoCareServiceSeed(
            String code,
            int durationHours,
            int priceCents) {
    }

    /**
     * The PRD 16 cache numbers (R-16b + the 10 000-entry bound), normative
     * defaults applied here so an unconfigured environment ships the contract.
     */
    public record CacheSeed(
            Integer availabilityTtlSeconds,
            Integer catalogTtlSeconds,
            Integer maxEntries) {

        public CacheSeed {
            availabilityTtlSeconds = availabilityTtlSeconds == null ? 30 : availabilityTtlSeconds;
            catalogTtlSeconds = catalogTtlSeconds == null ? 300 : catalogTtlSeconds;
            maxEntries = maxEntries == null ? 10000 : maxEntries;
        }
    }
}
