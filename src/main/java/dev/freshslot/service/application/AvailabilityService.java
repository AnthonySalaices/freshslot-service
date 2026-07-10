package dev.freshslot.service.application;

import dev.freshslot.service.domain.BlackoutCalendar;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.BookingRules;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.ServiceType;
import dev.freshslot.service.domain.SlotCatalog;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.domain.ZipZones;
import dev.freshslot.service.persistence.SlotCapacityEntity;
import dev.freshslot.service.persistence.SlotCapacityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * GET /v1/slots: the day's bookable slots for one (date, zip, serviceType),
 * filtered by cutoff and remaining capacity, empty on blackout dates and beyond
 * the maximum booking horizon.
 */
@Service
public class AvailabilityService {

    private final BookingPolicy policy;
    private final BookingRules rules;
    private final SlotCatalog catalog;
    private final BlackoutCalendar blackouts;
    private final SlotCapacityRepository capacityLedger;

    public AvailabilityService(BookingPolicy policy, BookingRules rules, SlotCatalog catalog,
                               BlackoutCalendar blackouts, SlotCapacityRepository capacityLedger) {
        this.policy = policy;
        this.rules = rules;
        this.catalog = catalog;
        this.blackouts = blackouts;
        this.capacityLedger = capacityLedger;
    }

    public record DayAvailability(LocalDate date, String zip, ServiceType serviceType,
                                  ZoneId zone, boolean blackout, List<OfferedSlot> slots) {
    }

    public record OfferedSlot(SlotId slot, int capacity, int remaining, OffsetDateTime cutoffAt) {
    }

    @Transactional(readOnly = true)
    public DayAvailability listSlots(String dateRaw, String zip, String serviceTypeRaw, Instant now) {
        LocalDate date = parseDate(dateRaw);
        if (!ZipZones.isValidZip(zip)) {
            throw DomainException.validation("Query parameter 'zip' must be a 5-digit ZIP code");
        }
        ServiceType serviceType = ServiceType.parse(serviceTypeRaw)
                .orElseThrow(() -> DomainException.validation(
                        "Query parameter 'serviceType' must be DELIVERY or PICKUP"));

        ZoneId zone = ZipZones.zoneFor(zip);
        boolean blackout = blackouts.isBlackout(date);

        List<OfferedSlot> offered = new ArrayList<>();
        if (!blackout && !rules.isBeyondMaxHorizon(date, zip, now)) {
            offered = collectOpenSlots(date, zip, serviceType, now);
        }
        return new DayAvailability(date, zip, serviceType, zone, blackout, offered);
    }

    private List<OfferedSlot> collectOpenSlots(LocalDate date, String zip,
                                               ServiceType serviceType, Instant now) {
        List<SlotId> day = new ArrayList<>();
        for (int hour = policy.firstSlotHour(); hour <= policy.lastSlotHour(); hour++) {
            day.add(new SlotId(date, zip, serviceType, hour));
        }
        // One query for the whole day's ledger rows; slots never booked have no row.
        Map<String, Integer> reservedBySlot = new HashMap<>();
        capacityLedger.findAllById(day.stream().map(SlotId::value).toList())
                .forEach(row -> reservedBySlot.put(row.slotId(), row.reserved()));

        List<OfferedSlot> offered = new ArrayList<>();
        for (SlotId slot : day) {
            if (rules.isPastCutoff(slot, now)) {
                continue; // also filters out every slot of a past date
            }
            int capacity = catalog.capacityOf(slot);
            int remaining = capacity - reservedBySlot.getOrDefault(slot.value(), 0);
            if (remaining <= 0) {
                continue;
            }
            offered.add(new OfferedSlot(slot, capacity, remaining,
                    catalog.cutoffAt(slot).toOffsetDateTime()));
        }
        return offered;
    }

    @Transactional(readOnly = true)
    public SlotCapacityView capacity(String rawSlotId) {
        SlotId slot = catalog.resolve(rawSlotId);
        if (blackouts.isBlackout(slot.date())) {
            throw DomainException.slotNotFound(rawSlotId);
        }
        int capacity = catalog.capacityOf(slot);
        int reserved = capacityLedger.findById(slot.value())
                .map(SlotCapacityEntity::reserved)
                .orElse(0);
        return new SlotCapacityView(slot.value(), capacity, reserved, capacity - reserved);
    }

    public record SlotCapacityView(String slotId, int capacity, int reserved, int remaining) {
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            throw DomainException.validation("Query parameter 'date' is required (YYYY-MM-DD)");
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw DomainException.validation("Query parameter 'date' must be YYYY-MM-DD, got: " + raw);
        }
    }
}
