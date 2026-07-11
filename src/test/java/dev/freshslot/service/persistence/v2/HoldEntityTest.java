package dev.freshslot.service.persistence.v2;

import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.store.V2ServiceType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The R-12b/R-12c TTL boundary as executable facts (AC-12.1): a hold is live
 * through exactly {@code expiresAt} — confirm at the boundary succeeds, one
 * second later the lazy expiry owns it. {@code lapsed} is the single
 * inclusive-boundary predicate every read and write path shares, and it must
 * agree with G11's strict {@code expires_at < now}.
 */
class HoldEntityTest {

    private static final Instant CREATED = Instant.parse("2026-07-14T15:00:00Z");
    private static final Instant EXPIRES = CREATED.plusSeconds(600);

    private static HoldEntity hold() {
        return new HoldEntity("hold-1", HoldEntity.Kind.CART,
                "w2-0460-20260715-RX_DELIVERY-1400", "store-0460", LocalDate.of(2026, 7, 15),
                V2ServiceType.RX_DELIVERY, "cust-1", CustomerTier.STANDARD, CREATED, EXPIRES);
    }

    @Test
    void liveStrictlyBeforeExpiry() {
        assertFalse(hold().lapsed(EXPIRES.minusSeconds(1)));
    }

    @Test
    void liveAtExactlyExpiresAtInclusive() {
        assertFalse(hold().lapsed(EXPIRES)); // AC-12.1: confirm at the boundary → 201
    }

    @Test
    void lapsedOneSecondPastExpiry() {
        assertTrue(hold().lapsed(EXPIRES.plusSeconds(1))); // …and +1 s → 410
    }

    @Test
    void clockPinnedBackwardsStillReadsLive() {
        // PRD 12 edge: expiresAt is an instant, so an earlier "now" satisfies
        // now ≤ expiresAt — deterministic, if odd; QA pins forward.
        assertFalse(hold().lapsed(CREATED.minusSeconds(3600)));
    }
}
