package dev.freshslot.service.domain;

/** The API's uniform error vocabulary, each code bound to its HTTP status. */
public enum ErrorCode {
    VALIDATION_ERROR(400),
    SLOT_NOT_FOUND(404),
    RESERVATION_NOT_FOUND(404),
    SLOT_FULL(409),
    RESERVATION_CANCELLED(409),
    CUTOFF_PASSED(422),
    HORIZON_EXCEEDED(422),
    BLACKOUT_DATE(422),
    STORE_NOT_FOUND(404),
    OUT_OF_AREA(404),
    SERVICE_NOT_OFFERED(422),
    STORE_CLOSED(422),
    POOL_EXHAUSTED(409),
    CROSS_TYPE_RESCHEDULE(422),
    PAYLOAD_EXCEEDED(422),
    OUT_OF_RANGE(422),
    WEATHER_GROUNDED(422),
    RX_LIMIT(409),
    RX_RESCHEDULE_FORBIDDEN(422),
    HOLD_NOT_FOUND(404),
    HOLD_EXPIRED(410),
    HOLD_ALREADY_CONFIRMED(409),
    IDEMPOTENCY_CONFLICT(409),
    WINDOW_NOT_FULL(409),
    WAITLIST_FULL(409),
    ALREADY_WAITLISTED(409),
    WAITLIST_NOT_FOUND(404),
    SNAPSHOT_NOT_FOUND(404),
    ORDER_TOO_LARGE(422),
    INTERNAL_ERROR(500);

    private final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
