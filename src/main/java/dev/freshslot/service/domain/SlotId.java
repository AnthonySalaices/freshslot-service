package dev.freshslot.service.domain;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * Slot identity is deterministic and public: {@code slot-<date>-<zip>-<serviceType>-<HH>},
 * e.g. {@code slot-2026-03-03-60601-DELIVERY-08}. There is no hidden slot catalog:
 * a slot exists iff its id is structurally valid, its hour is within the service
 * day, and its date is not blacked out (the latter two are checked by
 * {@link SlotCatalog}, which owns the policy).
 */
public record SlotId(LocalDate date, String zip, ServiceType serviceType, int startHour) {

    /** Structural parse only — no policy. Empty when the id cannot denote any slot. */
    public static Optional<SlotId> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        // slot-YYYY-MM-DD-zip-TYPE-HH -> exactly 7 dash-separated pieces
        String[] parts = raw.split("-");
        if (parts.length != 7 || !"slot".equals(parts[0])) {
            return Optional.empty();
        }
        try {
            LocalDate date = LocalDate.parse(parts[1] + "-" + parts[2] + "-" + parts[3]);
            String zip = parts[4];
            Optional<ServiceType> type = ServiceType.parse(parts[5]);
            int hour = Integer.parseInt(parts[6]);
            if (!ZipZones.isValidZip(zip) || type.isEmpty() || hour < 0 || hour > 23) {
                return Optional.empty();
            }
            return Optional.of(new SlotId(date, zip, type.get(), hour));
        } catch (DateTimeParseException | NumberFormatException e) {
            return Optional.empty();
        }
    }

    public static String format(LocalDate date, String zip, ServiceType serviceType, int startHour) {
        return "slot-%s-%s-%s-%02d".formatted(date, zip, serviceType, startHour);
    }

    public String value() {
        return format(date, zip, serviceType, startHour);
    }

    public ZoneId zone() {
        return ZipZones.zoneFor(zip);
    }

    public ZonedDateTime startAt() {
        return ZonedDateTime.of(date, LocalTime.of(startHour, 0), zone());
    }

    public ZonedDateTime endAt() {
        return startAt().plusHours(1);
    }
}
