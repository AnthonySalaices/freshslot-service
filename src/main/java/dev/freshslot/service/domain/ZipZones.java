package dev.freshslot.service.domain;

import java.time.ZoneId;

/**
 * Deterministic ZIP-to-timezone mapping, loosely modeled on US ZIP geography.
 * Part of FreshSlot's public contract: every time-based rule (cutoff, horizon)
 * is evaluated in the timezone this mapping derives for the slot's ZIP.
 */
public final class ZipZones {

    private ZipZones() {
    }

    public static boolean isValidZip(String zip) {
        return zip != null && zip.matches("\\d{5}");
    }

    /** ZIPs starting with "85" (Arizona) get America/Phoenix — the no-DST edge case. */
    public static ZoneId zoneFor(String zip) {
        if (zip.startsWith("85")) {
            return ZoneId.of("America/Phoenix");
        }
        return switch (zip.charAt(0)) {
            case '0', '1', '2', '3' -> ZoneId.of("America/New_York");
            case '4', '5', '6', '7' -> ZoneId.of("America/Chicago");
            case '8' -> ZoneId.of("America/Denver");
            default -> ZoneId.of("America/Los_Angeles");
        };
    }
}
