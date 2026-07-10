package dev.freshslot.service.api;

import dev.freshslot.service.api.dto.ApiDtos.ReservationResponse;
import dev.freshslot.service.api.dto.ApiDtos.RescheduleRequest;
import dev.freshslot.service.api.dto.ApiDtos.ReserveRequest;
import dev.freshslot.service.application.ReservationService;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.time.RequestClock;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReservationsController {

    private final ReservationService reservations;
    private final RequestClock clock;

    public ReservationsController(ReservationService reservations, RequestClock clock) {
        this.reservations = reservations;
        this.clock = clock;
    }

    @PostMapping("/v1/reservations")
    @ResponseStatus(HttpStatus.CREATED)
    public ReservationResponse reserve(@RequestBody(required = false) ReserveRequest request) {
        if (request == null) {
            throw DomainException.validation("Request body must be a JSON object");
        }
        return ReservationResponse.from(reservations.reserve(
                request.slotId(), request.customerId(), request.customerTier(), clock.now()));
    }

    @GetMapping("/v1/reservations/{id}")
    public ReservationResponse get(@PathVariable("id") String id) {
        return ReservationResponse.from(reservations.get(id));
    }

    @PutMapping("/v1/reservations/{id}/reschedule")
    public ReservationResponse reschedule(@PathVariable("id") String id,
                                          @RequestBody(required = false) RescheduleRequest request) {
        String newSlotId = request == null ? null : request.newSlotId();
        return ReservationResponse.from(reservations.reschedule(id, newSlotId, clock.now()));
    }

    @DeleteMapping("/v1/reservations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable("id") String id) {
        reservations.cancel(id);
    }
}
