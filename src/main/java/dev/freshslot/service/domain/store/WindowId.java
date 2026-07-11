package dev.freshslot.service.domain.store;

import dev.freshslot.service.domain.ServiceType;
import dev.freshslot.service.domain.SlotId;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

/**
 * v2 window identity (R-6h): {@code w2-<storeId4>-<yyyyMMdd>-<TYPE>-<HHmm>},
 * e.g. {@code w2-0460-20260715-ON_DEMAND-1000}. Type names use underscores,
 * never hyphens, so the id splits on '-' into exactly 5 pieces — a shape that
 * can never collide with the 7-piece v1 slot id, which keeps working forever.
 *
 * <p>Parsing is structural only; grid membership and type envelopes are
 * {@link WindowGrid}'s verdict. A parse failure at the existence gate is a
 * 404 SLOT_NOT_FOUND.
 */
public record WindowId(String storeId4, LocalDate date, V2ServiceType serviceType, LocalTime start) {

    private static final DateTimeFormatter BASIC_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    /** Structural parse only — no grid, no store. Empty when the id can denote no window. */
    public static Optional<WindowId> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        // w2-<storeId4>-<yyyyMMdd>-<TYPE>-<HHmm> -> exactly 5 dash-separated pieces
        String[] parts = raw.split("-");
        if (parts.length != 5 || !"w2".equals(parts[0]) || !parts[1].matches("\\d{4}")) {
            return Optional.empty();
        }
        try {
            LocalDate date = LocalDate.parse(parts[2], BASIC_DATE);
            Optional<V2ServiceType> type = V2ServiceType.parse(parts[3]);
            if (type.isEmpty() || !parts[4].matches("\\d{4}")) {
                return Optional.empty();
            }
            LocalTime start = LocalTime.of(
                    Integer.parseInt(parts[4].substring(0, 2)),
                    Integer.parseInt(parts[4].substring(2, 4)));
            return Optional.of(new WindowId(parts[1], date, type.get(), start));
        } catch (DateTimeException | NumberFormatException e) {
            return Optional.empty();
        }
    }

    public static String format(String storeId4, LocalDate date, V2ServiceType serviceType, LocalTime start) {
        return "w2-%s-%s-%s-%02d%02d".formatted(
                storeId4, date.format(BASIC_DATE), serviceType, start.getHour(), start.getMinute());
    }

    public String value() {
        return format(storeId4, date, serviceType, start);
    }

    /** The full {@code store-NNNN} id this window belongs to. */
    public String storeId() {
        return "store-" + storeId4;
    }

    /**
     * DR-2: a v2 DELIVERY/PICKUP window binds to the store's OWN ZIP ledger —
     * {@code slot-<date>-<store.zip>-<TYPE>-<HH>} — because the store fulfils
     * from one dock regardless of the customer's served ZIP. Pure function;
     * v1-pair types only.
     */
    public String toV1SlotId(Store store) {
        if (!serviceType.isV1Pair()) {
            throw new IllegalStateException("Only DELIVERY/PICKUP windows map to v1 slot ids: " + value());
        }
        return SlotId.format(date, store.zip(), ServiceType.valueOf(serviceType.name()), start.getHour());
    }
}
