package dev.freshslot.service.api.v2.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.freshslot.service.application.v2.V2AvailabilityService;
import dev.freshslot.service.domain.store.HolidayOverride;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreHours;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The v2 wire contract (TECH-SPEC §2.3–2.4). Like the v1 DTOs, every
 * timestamp/time is rendered as a string here so serialization can never
 * drift with a Jackson upgrade or mapper setting. Fee blocks, weather flags
 * and the cache-status header are later work packages — all additive.
 */
public final class V2Dtos {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private V2Dtos() {
    }

    public record HoursView(String open, String close) {

        static HoursView from(StoreHours hours) {
            return new HoursView(hours.open().format(HH_MM), hours.close().format(HH_MM));
        }
    }

    /** Times are null on a full-day closure — rendered as JSON nulls, per the contract. */
    public record HolidayOverrideView(String date, boolean closed, String open, String close) {

        static HolidayOverrideView from(HolidayOverride override) {
            return new HolidayOverrideView(
                    override.date().toString(),
                    override.closed(),
                    override.open() == null ? null : override.open().format(HH_MM),
                    override.close() == null ? null : override.close().format(HH_MM));
        }
    }

    public record StoreView(
            String storeId,
            String name,
            String zip,
            BigDecimal lat,
            BigDecimal lon,
            String timezone,
            List<String> capabilities,
            List<String> servedZips,
            Map<String, HoursView> hours,
            List<HolidayOverrideView> holidayOverrides) {

        public static StoreView from(Store store) {
            Map<String, HoursView> hours = new LinkedHashMap<>();
            for (DayOfWeek day : DayOfWeek.values()) {
                StoreHours dayHours = store.hours().get(day);
                if (dayHours != null) {
                    hours.put(day.name(), HoursView.from(dayHours));
                }
            }
            return new StoreView(
                    store.storeId(),
                    store.name(),
                    store.zip(),
                    store.lat(),
                    store.lon(),
                    store.zone().getId(),
                    store.capabilities().stream().sorted().map(Enum::name).toList(),
                    store.servedZips(),
                    hours,
                    store.holidayOverrides().values().stream()
                            .sorted(Comparator.comparing(HolidayOverride::date))
                            .map(HolidayOverrideView::from)
                            .toList());
        }
    }

    public record StoresResponse(List<StoreView> stores) {

        public static StoresResponse from(List<Store> stores) {
            return new StoresResponse(stores.stream().map(StoreView::from).toList());
        }
    }

    /**
     * One listed window. {@code serviceCode} appears only on serviceCode-
     * filtered AUTO_CARE listings; {@code limitingFactor} is always NONE on a
     * listed window (remaining &gt; 0 is a listing precondition, R-7d).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WindowView(
            String windowId,
            String date,
            String startTime,
            String endTime,
            String serviceType,
            int capacity,
            int remaining,
            String limitingFactor,
            String cutoffAt,
            String serviceCode) {
    }

    public record AvailabilityResponse(
            String storeId,
            String date,
            String serviceType,
            String tier,
            String timezone,
            boolean blackout,
            boolean storeClosed,
            List<WindowView> windows) {

        public static AvailabilityResponse from(V2AvailabilityService.DayWindows day) {
            List<WindowView> windows = day.windows().stream()
                    .map(offered -> toView(day, offered))
                    .toList();
            return new AvailabilityResponse(
                    day.store().storeId(),
                    day.date().toString(),
                    day.serviceType().name(),
                    day.tier().name(),
                    day.store().zone().getId(),
                    day.blackout(),
                    day.storeClosed(),
                    windows);
        }

        private static WindowView toView(V2AvailabilityService.DayWindows day,
                                         V2AvailabilityService.OfferedWindow offered) {
            return new WindowView(
                    offered.window().id().value(),
                    day.date().toString(),
                    offered.window().start().format(HH_MM),
                    offered.window().end().format(HH_MM),
                    day.serviceType().name(),
                    offered.capacity(),
                    offered.remaining(),
                    "NONE",
                    offered.cutoffAt().toString(),
                    offered.serviceCode());
        }
    }
}
