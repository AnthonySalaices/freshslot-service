package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.V2RescheduleRequest;
import dev.freshslot.service.api.v2.dto.V2Dtos.V2ReservationView;
import dev.freshslot.service.api.v2.dto.V2Dtos.V2ReserveRequest;
import dev.freshslot.service.application.v2.V2ReservationService;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.v2.V2ReservationEntity;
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

/** The v2 reservation surface (TECH-SPEC §2.6): book, get, reschedule, cancel. */
@RestController
public class ReservationsControllerV2 {

    private final V2ReservationService reservations;
    private final StoreCatalogV2 catalog;
    private final V2Policy v2Policy;
    private final RequestClock clock;

    public ReservationsControllerV2(V2ReservationService reservations, StoreCatalogV2 catalog,
                                    V2Policy v2Policy, RequestClock clock) {
        this.reservations = reservations;
        this.catalog = catalog;
        this.v2Policy = v2Policy;
        this.clock = clock;
    }

    @PostMapping("/v2/reservations")
    @ResponseStatus(HttpStatus.CREATED)
    public V2ReservationView reserve(@RequestBody(required = false) V2ReserveRequest request) {
        if (request == null) {
            throw DomainException.validation("Request body must be a JSON object");
        }
        return view(reservations.book(request.toDraft(), clock.now()));
    }

    @GetMapping("/v2/reservations/{id}")
    public V2ReservationView get(@PathVariable("id") String id) {
        return view(reservations.get(id));
    }

    @PutMapping("/v2/reservations/{id}/reschedule")
    public V2ReservationView reschedule(@PathVariable("id") String id,
                                        @RequestBody(required = false) V2RescheduleRequest request) {
        String newWindowId = request == null ? null : request.newWindowId();
        return view(reservations.reschedule(id, newWindowId, clock.now()));
    }

    @DeleteMapping("/v2/reservations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable("id") String id) {
        reservations.cancel(id, clock.now());
    }

    private V2ReservationView view(V2ReservationEntity reservation) {
        Store store = catalog.byId(reservation.storeId())
                .orElseThrow(() -> DomainException.storeNotFound(reservation.storeId()));
        int duration = switch (reservation.serviceType()) {
            case ON_DEMAND -> 2;
            case AUTO_CARE -> v2Policy.autoCareDurationHours(reservation.serviceCode()).orElse(1);
            default -> 1;
        };
        return V2ReservationView.from(reservation, store, duration);
    }
}
