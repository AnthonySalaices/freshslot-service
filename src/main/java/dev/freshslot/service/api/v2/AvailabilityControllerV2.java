package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.AvailabilityResponse;
import dev.freshslot.service.application.v2.V2AvailabilityService;
import dev.freshslot.service.time.RequestClock;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * v2 availability reads: store-scoped, plus the zip-resolved convenience
 * form. Every response carries {@code X-Cache-Status: HIT | MISS | BYPASS}
 * (R-16f) straight off the service's {@code AvailabilityResult} — no filters,
 * no ThreadLocals (§10.3). v1 endpoints emit no such header, ever.
 */
@RestController
public class AvailabilityControllerV2 {

    static final String CACHE_STATUS_HEADER = "X-Cache-Status";

    private final V2AvailabilityService availability;
    private final RequestClock clock;

    public AvailabilityControllerV2(V2AvailabilityService availability, RequestClock clock) {
        this.availability = availability;
        this.clock = clock;
    }

    @GetMapping("/v2/stores/{id}/availability")
    public ResponseEntity<AvailabilityResponse> forStore(
            @PathVariable("id") String id,
            @RequestParam(name = "date", required = false) String date,
            @RequestParam(name = "serviceType", required = false) String serviceType,
            @RequestParam(name = "tier", required = false) String tier,
            @RequestParam(name = "serviceCode", required = false) String serviceCode) {
        return respond(availability.listForStore(id, date, serviceType, tier, serviceCode, clock.now()));
    }

    @GetMapping("/v2/availability")
    public ResponseEntity<AvailabilityResponse> forZip(
            @RequestParam(name = "zip", required = false) String zip,
            @RequestParam(name = "date", required = false) String date,
            @RequestParam(name = "serviceType", required = false) String serviceType,
            @RequestParam(name = "tier", required = false) String tier,
            @RequestParam(name = "serviceCode", required = false) String serviceCode) {
        return respond(availability.listForZip(zip, date, serviceType, tier, serviceCode, clock.now()));
    }

    private static ResponseEntity<AvailabilityResponse> respond(
            V2AvailabilityService.AvailabilityResult result) {
        return ResponseEntity.ok()
                .header(CACHE_STATUS_HEADER, result.cacheStatus().name())
                .body(AvailabilityResponse.from(result.day()));
    }
}
