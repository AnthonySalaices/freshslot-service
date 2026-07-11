package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.HoldView;
import dev.freshslot.service.api.v2.dto.V2Dtos.V2ReservationView;
import dev.freshslot.service.api.v2.dto.V2Dtos.V2ReserveRequest;
import dev.freshslot.service.application.v2.HoldService;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The v2 hold surface (TECH-SPEC §2.7): create, get, confirm, cancel. The
 * create request is exactly the §2.6 reservation union — a hold is a booking
 * that parks — and confirm answers with a full reservation view.
 */
@RestController
public class HoldsController {

    private final HoldService holds;
    private final StoreCatalogV2 catalog;
    private final V2Policy v2Policy;
    private final RequestClock clock;

    public HoldsController(HoldService holds, StoreCatalogV2 catalog,
                           V2Policy v2Policy, RequestClock clock) {
        this.holds = holds;
        this.catalog = catalog;
        this.v2Policy = v2Policy;
        this.clock = clock;
    }

    @PostMapping("/v2/holds")
    @ResponseStatus(HttpStatus.CREATED)
    public HoldView create(@RequestBody(required = false) V2ReserveRequest request) {
        if (request == null) {
            throw DomainException.validation("Request body must be a JSON object");
        }
        return HoldView.from(holds.create(request.toDraft(), clock.now()));
    }

    @GetMapping("/v2/holds/{id}")
    public HoldView get(@PathVariable("id") String id) {
        return HoldView.from(holds.get(id, clock.now()));
    }

    @PostMapping("/v2/holds/{id}/confirm")
    @ResponseStatus(HttpStatus.CREATED)
    public V2ReservationView confirm(@PathVariable("id") String id) {
        return view(holds.confirm(id, clock.now()));
    }

    @DeleteMapping("/v2/holds/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") String id) {
        holds.delete(id, clock.now());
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
