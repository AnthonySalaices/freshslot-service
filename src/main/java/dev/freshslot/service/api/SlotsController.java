package dev.freshslot.service.api;

import dev.freshslot.service.api.dto.ApiDtos.CapacityResponse;
import dev.freshslot.service.api.dto.ApiDtos.SlotsResponse;
import dev.freshslot.service.application.AvailabilityService;
import dev.freshslot.service.time.RequestClock;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SlotsController {

    private final AvailabilityService availability;
    private final RequestClock clock;

    public SlotsController(AvailabilityService availability, RequestClock clock) {
        this.availability = availability;
        this.clock = clock;
    }

    @GetMapping("/v1/slots")
    public SlotsResponse listSlots(
            @RequestParam(name = "date", required = false) String date,
            @RequestParam(name = "zip", required = false) String zip,
            @RequestParam(name = "serviceType", required = false) String serviceType) {
        return SlotsResponse.from(availability.listSlots(date, zip, serviceType, clock.now()));
    }

    @GetMapping("/v1/capacity/{slotId}")
    public CapacityResponse capacity(@PathVariable("slotId") String slotId) {
        return CapacityResponse.from(availability.capacity(slotId));
    }
}
