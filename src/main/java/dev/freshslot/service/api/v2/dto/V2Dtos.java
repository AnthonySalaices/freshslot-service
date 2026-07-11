package dev.freshslot.service.api.v2.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.freshslot.service.application.v2.BookingCommand;
import dev.freshslot.service.application.v2.V2AvailabilityService;
import dev.freshslot.service.application.v2.WaitlistService;
import dev.freshslot.service.domain.store.HolidayOverride;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreHours;
import dev.freshslot.service.domain.store.WindowId;
import dev.freshslot.service.domain.v2.FeeQuote;
import dev.freshslot.service.persistence.v2.CapacitySnapshotEntity;
import dev.freshslot.service.persistence.v2.HoldEntity;
import dev.freshslot.service.persistence.v2.V2ReservationEntity;
import dev.freshslot.service.persistence.v2.WaitlistEntryEntity;
import dev.freshslot.service.persistence.v2.WeatherStateEntity;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The v2 wire contract (TECH-SPEC §2.3–2.4). Like the v1 DTOs, every
 * timestamp/time is rendered as a string here so serialization can never
 * drift with a Jackson upgrade or mapper setting — fees included: DR-12 pins
 * them as exactly-two-decimal strings rendered from integer cents.
 */
public final class V2Dtos {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private V2Dtos() {
    }

    /** Coordinates echo without storage-scale zero padding (42.350500 → 42.3505). */
    private static BigDecimal normalized(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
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
     * The R-14c fees block: exact two-decimal strings from integer cents
     * (DR-12), quoted per tier in availability and frozen on reservations and
     * holds (R-14d). PICKUP's $0.00 still renders the full block — absence of
     * fee is a number, not a missing field.
     */
    public record FeesView(String baseFee, String surgeFee, String totalFee, String currency) {

        public static FeesView from(FeeQuote quote) {
            return of(quote.baseFeeCents(), quote.surgeFeeCents(), quote.totalFeeCents());
        }

        public static FeesView of(int baseCents, int surgeCents, int totalCents) {
            return new FeesView(FeeQuote.render(baseCents), FeeQuote.render(surgeCents),
                    FeeQuote.render(totalCents), "USD");
        }
    }

    /**
     * One listed window. {@code serviceCode} appears only on serviceCode-
     * filtered AUTO_CARE listings; {@code limitingFactor} is always NONE on a
     * listed window (remaining &gt; 0 is a listing precondition, R-7d);
     * {@code fees} is omitted only on unfiltered AUTO_CARE listings (DR-4 —
     * a per-hour capacity view is not a priceable offer).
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
            String serviceCode,
            FeesView fees) {
    }

    /** Weather fields appear on DRONE_DELIVERY responses only (DR-10); null elsewhere. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AvailabilityResponse(
            String storeId,
            String date,
            String serviceType,
            String tier,
            String timezone,
            boolean blackout,
            boolean storeClosed,
            String weather,
            Boolean grounded,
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
                    day.weather() == null ? null : day.weather().name(),
                    day.grounded(),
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
                    offered.serviceCode(),
                    offered.fees() == null ? null : FeesView.from(offered.fees()));
        }
    }

    /**
     * The §2.6 booking request — the union of every type's fields; per-type
     * legality (alien fields → 400) is the gate's validation stage, so this
     * record captures everything verbatim, defaults included as nulls.
     * {@code itemCount} binds untyped (R-17a): a fractional or string value
     * must reach the gate's shape check as-is, never coerced en route.
     */
    public record V2ReserveRequest(
            String windowId,
            String customerId,
            String customerTier,
            BigDecimal payloadLbs,
            BigDecimal dropoffLat,
            BigDecimal dropoffLon,
            String rxRef,
            Boolean controlled,
            Boolean idVerificationRequired,
            Boolean signatureRequired,
            String serviceCode,
            Object itemCount) {

        public BookingCommand.Draft toDraft() {
            return new BookingCommand.Draft(windowId, customerId, customerTier,
                    payloadLbs, dropoffLat, dropoffLon, rxRef,
                    controlled, idVerificationRequired, signatureRequired, serviceCode, itemCount);
        }
    }

    public record V2RescheduleRequest(String newWindowId) {
    }

    /**
     * The §2.6 reservation view. Per-type fields are echoed for their own
     * type and absent for every other; nothing from the R-9e never-list can
     * appear because nothing stores it. {@code fees} is the FROZEN block
     * (R-14d): the at-commitment quote, replaced only by a successful
     * reschedule's re-quote — never by later surge or utilization shifts.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record V2ReservationView(
            String reservationId,
            String windowId,
            String storeId,
            String date,
            String serviceType,
            String startTime,
            String endTime,
            String timezone,
            String customerId,
            String customerTier,
            String status,
            String rescheduledFrom,
            String holdId,
            BigDecimal payloadLbs,
            BigDecimal dropoffLat,
            BigDecimal dropoffLon,
            String rxRef,
            Boolean controlled,
            Boolean idVerificationRequired,
            Boolean signatureRequired,
            String serviceCode,
            Integer itemCount,
            FeesView fees,
            String createdAt,
            String updatedAt) {

        public static V2ReservationView from(V2ReservationEntity r, Store store, int durationHours) {
            LocalTime start = WindowId.parse(r.windowId()).orElseThrow().start();
            return new V2ReservationView(
                    r.reservationId(),
                    r.windowId(),
                    r.storeId(),
                    r.date().toString(),
                    r.serviceType().name(),
                    start.format(HH_MM),
                    start.plusHours(durationHours).format(HH_MM),
                    store.zone().getId(),
                    r.customerId(),
                    r.customerTier().name(),
                    r.status().name(),
                    r.rescheduledFrom(),
                    r.holdId(),
                    r.payloadLbs() == null ? null : r.payloadLbs().setScale(2),
                    normalized(r.dropoffLat()),
                    normalized(r.dropoffLon()),
                    r.rxRef(),
                    r.controlled(),
                    r.idVerificationRequired(),
                    r.signatureRequired(),
                    r.serviceCode(),
                    r.itemCount(),
                    FeesView.of(r.baseFeeCents(), r.surgeFeeCents(), r.totalFeeCents()),
                    r.createdAt().toString(),
                    r.updatedAt().toString());
        }
    }

    /** The §2.4 capacity mirror for one window; never cutoff-filtered. */
    public record V2CapacityResponse(
            String windowId,
            String storeId,
            String date,
            String serviceType,
            int capacity,
            int booked,
            int activeHolds,
            int remaining,
            String limitingFactor,
            int waitlistDepth) {

        public static V2CapacityResponse from(V2AvailabilityService.WindowCapacityView view) {
            return new V2CapacityResponse(
                    view.windowId().value(),
                    view.store().storeId(),
                    view.windowId().date().toString(),
                    view.windowId().serviceType().name(),
                    view.capacity(),
                    view.booked(),
                    view.activeHolds(),
                    view.remaining(),
                    view.limitingFactor(),
                    view.waitlistDepth());
        }
    }

    /** The §2.5 pool observability read. Hour keys span the pool-hour domain. */
    public record PoolView(
            String poolType,
            int size,
            int committed,
            Map<String, Integer> committedByHour,
            Map<String, Integer> availableByHour) {
    }

    public record PoolsResponse(String storeId, String date, List<PoolView> pools) {

        public static PoolsResponse from(V2AvailabilityService.PoolsView view) {
            return new PoolsResponse(
                    view.store().storeId(),
                    view.date().toString(),
                    view.pools().stream()
                            .map(pool -> new PoolView(pool.poolType().name(), pool.size(),
                                    pool.committed(), pool.committedByHour(), pool.availableByHour()))
                            .toList());
        }
    }

    /**
     * The §2.7 hold view. Status is whatever the row says AFTER the service's
     * lazy-expiry pass, so an ACTIVE row past its expiresAt never reaches the
     * wire. Type fields echo like the reservation view; {@code fees} froze at
     * hold creation (R-14d) and is what confirm copies onto the reservation.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record HoldView(
            String holdId,
            String kind,
            String windowId,
            String storeId,
            String date,
            String serviceType,
            String status,
            String customerId,
            String customerTier,
            BigDecimal payloadLbs,
            BigDecimal dropoffLat,
            BigDecimal dropoffLon,
            String rxRef,
            Boolean controlled,
            Boolean idVerificationRequired,
            Boolean signatureRequired,
            String serviceCode,
            Integer itemCount,
            FeesView fees,
            String createdAt,
            String expiresAt,
            String reservationId) {

        public static HoldView from(HoldEntity hold) {
            return new HoldView(
                    hold.holdId(),
                    hold.kind().name(),
                    hold.windowId(),
                    hold.storeId(),
                    hold.date().toString(),
                    hold.serviceType().name(),
                    hold.status().name(),
                    hold.customerId(),
                    hold.customerTier().name(),
                    hold.payloadLbs() == null ? null : hold.payloadLbs().setScale(2),
                    normalized(hold.dropoffLat()),
                    normalized(hold.dropoffLon()),
                    hold.rxRef(),
                    hold.controlled(),
                    hold.idVerificationRequired(),
                    hold.signatureRequired(),
                    hold.serviceCode(),
                    hold.itemCount(),
                    FeesView.of(hold.baseFeeCents(), hold.surgeFeeCents(), hold.totalFeeCents()),
                    hold.createdAt().toString(),
                    hold.expiresAt().toString(),
                    hold.reservationId());
        }
    }

    /**
     * The §2.8 waitlist entry view: {@code position} only while ACTIVE
     * (derived, 1-based, R-13e); {@code holdId} once PROMOTED.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WaitlistEntryView(
            String waitlistId,
            String windowId,
            String storeId,
            String date,
            String serviceType,
            String serviceCode,
            String customerId,
            String status,
            Integer position,
            String holdId,
            String joinedAt) {

        public static WaitlistEntryView from(WaitlistService.EntryView view) {
            WaitlistEntryEntity entry = view.entry();
            return new WaitlistEntryView(
                    entry.waitlistId(),
                    entry.windowId(),
                    entry.storeId(),
                    entry.date().toString(),
                    entry.serviceType().name(),
                    entry.serviceCode(),
                    entry.customerId(),
                    entry.status().name(),
                    view.position(),
                    entry.holdId(),
                    entry.joinedAt().toString());
        }
    }

    /** One §2.9 snapshot listing row — metadata only; the document itself is fetched by id. */
    public record SnapshotMetaView(String snapshotId, int seq, String takenAt, String trigger) {

        static SnapshotMetaView from(CapacitySnapshotEntity snapshot) {
            return new SnapshotMetaView(snapshot.snapshotId(), snapshot.seq(),
                    snapshot.takenAt().toString(), snapshot.triggerKind());
        }
    }

    /** The §2.9 day listing: surviving snapshots only, seq ascending (R-15c/R-15d). */
    public record SnapshotListResponse(String storeId, String date, List<SnapshotMetaView> snapshots) {

        public static SnapshotListResponse from(String storeId, String date,
                                                List<CapacitySnapshotEntity> snapshots) {
            return new SnapshotListResponse(storeId, date,
                    snapshots.stream().map(SnapshotMetaView::from).toList());
        }
    }

    /** The §2.10 weather admin shape; updatedAt is null for the CLEAR default. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record WeatherStateView(String storeId, String condition, String updatedAt) {

        public static WeatherStateView of(String storeId, String condition, WeatherStateEntity state) {
            return new WeatherStateView(storeId, condition,
                    state == null ? null : state.updatedAt().toString());
        }
    }

    public record WeatherPutRequest(String condition) {
    }
}
