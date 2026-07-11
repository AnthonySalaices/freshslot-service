package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.V2ReserveRequest;
import dev.freshslot.service.api.v2.dto.V2Dtos.WaitlistEntryView;
import dev.freshslot.service.application.v2.WaitlistService;
import dev.freshslot.service.domain.DomainException;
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
 * The v2 waitlist surface (TECH-SPEC §2.8): join, get, leave. The join
 * request is the §2.6 booking union — a promotion must be able to become a
 * real booking — and the v1 pair is rejected at the gate (R-13a).
 */
@RestController
public class WaitlistController {

    private final WaitlistService waitlist;
    private final RequestClock clock;

    public WaitlistController(WaitlistService waitlist, RequestClock clock) {
        this.waitlist = waitlist;
        this.clock = clock;
    }

    @PostMapping("/v2/waitlist")
    @ResponseStatus(HttpStatus.CREATED)
    public WaitlistEntryView join(@RequestBody(required = false) V2ReserveRequest request) {
        if (request == null) {
            throw DomainException.validation("Request body must be a JSON object");
        }
        return WaitlistEntryView.from(waitlist.join(request.toDraft(), clock.now()));
    }

    @GetMapping("/v2/waitlist/{id}")
    public WaitlistEntryView get(@PathVariable("id") String id) {
        return WaitlistEntryView.from(waitlist.get(id, clock.now()));
    }

    @DeleteMapping("/v2/waitlist/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@PathVariable("id") String id) {
        waitlist.leave(id, clock.now());
    }
}
