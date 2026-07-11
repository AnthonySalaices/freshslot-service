package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.PoolsResponse;
import dev.freshslot.service.application.v2.V2AvailabilityService;
import dev.freshslot.service.time.RequestClock;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /v2/stores/{id}/pools?date= — pool observability (PRD 7 R-7j): per
 * pool, the per-hour commitments and the day's peak, DRIVER included
 * (reporting only, never gating). Never cached; sweeps expired holds first.
 */
@RestController
public class PoolsController {

    private final V2AvailabilityService availability;
    private final RequestClock clock;

    public PoolsController(V2AvailabilityService availability, RequestClock clock) {
        this.availability = availability;
        this.clock = clock;
    }

    @GetMapping("/v2/stores/{id}/pools")
    public PoolsResponse pools(@PathVariable("id") String id,
                               @RequestParam(name = "date", required = false) String date) {
        return PoolsResponse.from(availability.poolsFor(id, date, clock.now()));
    }
}
