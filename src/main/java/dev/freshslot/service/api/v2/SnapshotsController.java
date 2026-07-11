package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.SnapshotListResponse;
import dev.freshslot.service.application.v2.SnapshotService;
import dev.freshslot.service.time.RequestClock;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The capacity-snapshot surface (TECH-SPEC §2.9, PRD 15). The POST and the
 * by-id GET return the stored document STRING verbatim — the bytes were
 * serialized exactly once at creation, so a snapshot fetched before and after
 * later bookings is byte-identical (AC-15.5) and never touches the L2 cache
 * (R-15e).
 */
@RestController
public class SnapshotsController {

    private final SnapshotService snapshots;
    private final RequestClock clock;

    public SnapshotsController(SnapshotService snapshots, RequestClock clock) {
        this.snapshots = snapshots;
        this.clock = clock;
    }

    @PostMapping(value = "/v2/stores/{id}/snapshots", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public String take(@PathVariable("id") String id,
                       @RequestParam(name = "date", required = false) String date) {
        return snapshots.take(id, date, clock.now());
    }

    @GetMapping("/v2/stores/{id}/snapshots")
    public SnapshotListResponse list(@PathVariable("id") String id,
                                     @RequestParam(name = "date", required = false) String date) {
        return SnapshotListResponse.from(id, date, snapshots.list(id, date));
    }

    @GetMapping(value = "/v2/stores/{id}/snapshots/{snapshotId}",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public String get(@PathVariable("id") String id,
                      @PathVariable("snapshotId") String snapshotId) {
        return snapshots.document(id, snapshotId);
    }
}
