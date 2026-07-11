package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.V2CapacityResponse;
import dev.freshslot.service.application.v2.V2AvailabilityService;
import dev.freshslot.service.time.RequestClock;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /v2/capacity/{windowId} — the v1 capacity endpoint's v2 mirror
 * (TECH-SPEC §2.4): one window's counters and limiting factor, never
 * cutoff-filtered, never cached.
 */
@RestController
public class CapacityControllerV2 {

    private final V2AvailabilityService availability;
    private final RequestClock clock;

    public CapacityControllerV2(V2AvailabilityService availability, RequestClock clock) {
        this.availability = availability;
        this.clock = clock;
    }

    @GetMapping("/v2/capacity/{windowId}")
    public V2CapacityResponse capacity(@PathVariable("windowId") String windowId) {
        return V2CapacityResponse.from(availability.capacityFor(windowId, clock.now()));
    }
}
