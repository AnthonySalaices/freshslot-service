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
    INTERNAL_ERROR(500);

    private final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
