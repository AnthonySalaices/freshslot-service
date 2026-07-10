package dev.freshslot.service.api.dto;

import dev.freshslot.service.application.AvailabilityService;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.persistence.ReservationEntity;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * The published wire contract. Timestamps are rendered as strings here — the
 * exact formats are pinned by the consumer-side JSON schemas, so serialization
 * must never drift with a Jackson upgrade or a mapper setting.
 */
public final class ApiDtos {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private ApiDtos() {
    }

    public record SlotView(
            String slotId,
            String date,
            String startTime,
            String endTime,
            String timezone,
            String zip,
            String serviceType,
            int capacity,
            int remaining,
            String cutoffAt) {
    }

    public record SlotsResponse(
            String date,
            String zip,
            String serviceType,
            String timezone,
            boolean blackout,
            List<SlotView> slots) {

        public static SlotsResponse from(AvailabilityService.DayAvailability day) {
            List<SlotView> slots = day.slots().stream()
                    .map(offered -> toView(offered))
                    .toList();
            return new SlotsResponse(
                    day.date().toString(),
                    day.zip(),
                    day.serviceType().name(),
                    day.zone().getId(),
                    day.blackout(),
                    slots);
        }

        private static SlotView toView(AvailabilityService.OfferedSlot offered) {
            SlotId slot = offered.slot();
            return new SlotView(
                    slot.value(),
                    slot.date().toString(),
                    slot.startAt().toLocalTime().format(HH_MM),
                    slot.endAt().toLocalTime().format(HH_MM),
                    slot.zone().getId(),
                    slot.zip(),
                    slot.serviceType().name(),
                    offered.capacity(),
                    offered.remaining(),
                    offered.cutoffAt().toString());
        }
    }

    public record ReservationResponse(
            String reservationId,
            String slotId,
            String customerId,
            String customerTier,
            String status,
            String rescheduledFrom,
            String createdAt,
            String updatedAt) {

        public static ReservationResponse from(ReservationEntity reservation) {
            return new ReservationResponse(
                    reservation.reservationId(),
                    reservation.slotId(),
                    reservation.customerId(),
                    reservation.customerTier().name(),
                    reservation.status().name(),
                    reservation.rescheduledFrom(),
                    reservation.createdAt().toString(),
                    reservation.updatedAt().toString());
        }
    }

    public record CapacityResponse(String slotId, int capacity, int reserved, int remaining) {

        public static CapacityResponse from(AvailabilityService.SlotCapacityView view) {
            return new CapacityResponse(view.slotId(), view.capacity(), view.reserved(), view.remaining());
        }
    }

    public record ReserveRequest(String slotId, String customerId, String customerTier) {
    }

    public record RescheduleRequest(String newSlotId) {
    }

    public record ErrorResponse(ErrorBody error) {

        public record ErrorBody(String code, String message) {
        }

        public static ErrorResponse of(String code, String message) {
            return new ErrorResponse(new ErrorBody(code, message));
        }
    }
}
