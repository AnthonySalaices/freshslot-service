package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.AvailabilityResponse;
import dev.freshslot.service.application.v2.V2AvailabilityService;
import dev.freshslot.service.time.RequestClock;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * v2 availability reads: store-scoped, plus the zip-resolved convenience
 * form. The {@code X-Cache-Status} header is added when the L2 cache lands
 * (the service already returns the status alongside the body).
 */
@RestController
public class AvailabilityControllerV2 {

    private final V2AvailabilityService availability;
    private final RequestClock clock;

    public AvailabilityControllerV2(V2AvailabilityService availability, RequestClock clock) {
        this.availability = availability;
        this.clock = clock;
    }

    @GetMapping("/v2/stores/{id}/availability")
    public AvailabilityResponse forStore(
            @PathVariable("id") String id,
            @RequestParam(name = "date", required = false) String date,
            @RequestParam(name = "serviceType", required = false) String serviceType,
            @RequestParam(name = "tier", required = false) String tier,
            @RequestParam(name = "serviceCode", required = false) String serviceCode) {
        return AvailabilityResponse.from(
                availability.listForStore(id, date, serviceType, tier, serviceCode, clock.now()).day());
    }

    @GetMapping("/v2/availability")
    public AvailabilityResponse forZip(
            @RequestParam(name = "zip", required = false) String zip,
            @RequestParam(name = "date", required = false) String date,
            @RequestParam(name = "serviceType", required = false) String serviceType,
            @RequestParam(name = "tier", required = false) String tier,
            @RequestParam(name = "serviceCode", required = false) String serviceCode) {
        return AvailabilityResponse.from(
                availability.listForZip(zip, date, serviceType, tier, serviceCode, clock.now()).day());
    }
}
