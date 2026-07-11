package dev.freshslot.service.application.v2;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The R-12e key format ({@code [A-Za-z0-9_-]{1,64}}, 400 before anything
 * else) and the same-body hash, pinned at their boundaries.
 */
class IdempotencyServiceTest {

    @Test
    void acceptsTheFullAlphabetAndBothLengthBounds() {
        assertTrue(IdempotencyService.validKey("k"));
        assertTrue(IdempotencyService.validKey("AZaz09_-"));
        assertTrue(IdempotencyService.validKey("k".repeat(64)));
    }

    @Test
    void rejectsEmptyOverlongAndAlienCharacters() {
        assertFalse(IdempotencyService.validKey(null));
        assertFalse(IdempotencyService.validKey(""));
        assertFalse(IdempotencyService.validKey("k".repeat(65)));
        assertFalse(IdempotencyService.validKey("has space"));
        assertFalse(IdempotencyService.validKey("has.dot"));
        assertFalse(IdempotencyService.validKey("has:colon"));
        assertFalse(IdempotencyService.validKey("naïve"));
    }

    @Test
    void bodyHashIsByteExactNotShapeAware() {
        byte[] body = "{\"windowId\":\"w\"}".getBytes(StandardCharsets.UTF_8);
        byte[] reordered = "{\"windowId\": \"w\"}".getBytes(StandardCharsets.UTF_8);
        // Whitespace is a different body (R-12e is byte-identical, not
        // semantically-identical): same key + this body → 409.
        assertEquals(IdempotencyService.bodyHash(body), IdempotencyService.bodyHash(body.clone()));
        assertNotEquals(IdempotencyService.bodyHash(body), IdempotencyService.bodyHash(reordered));
        assertEquals(64, IdempotencyService.bodyHash(new byte[0]).length()); // empty body hashes too
    }
}
