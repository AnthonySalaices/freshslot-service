package dev.freshslot.service.domain;

/** A business-rule rejection; rendered by the web layer as the uniform error envelope. */
public class DomainException extends RuntimeException {

    private final ErrorCode code;

    public DomainException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }

    public static DomainException validation(String message) {
        return new DomainException(ErrorCode.VALIDATION_ERROR, message);
    }

    public static DomainException slotNotFound(String slotId) {
        return new DomainException(ErrorCode.SLOT_NOT_FOUND, "No such slot: " + slotId);
    }

    public static DomainException reservationNotFound(String id) {
        return new DomainException(ErrorCode.RESERVATION_NOT_FOUND, "No such reservation: " + id);
    }

    public static DomainException blackout(String slotId) {
        return new DomainException(ErrorCode.BLACKOUT_DATE, "Slot falls on a blackout date: " + slotId);
    }

    public static DomainException horizonExceeded(CustomerTier tier, int horizonDays) {
        return new DomainException(ErrorCode.HORIZON_EXCEEDED,
                tier + " customers may book at most " + horizonDays + " days ahead");
    }

    public static DomainException cutoffPassed(String slotId) {
        return new DomainException(ErrorCode.CUTOFF_PASSED, "Booking cutoff has passed for slot: " + slotId);
    }

    public static DomainException slotFull(String slotId) {
        return new DomainException(ErrorCode.SLOT_FULL, "Slot is at capacity: " + slotId);
    }

    public static DomainException reservationCancelled(String id) {
        return new DomainException(ErrorCode.RESERVATION_CANCELLED,
                "Reservation is cancelled and cannot be rescheduled: " + id);
    }

    public static DomainException storeNotFound(String storeId) {
        return new DomainException(ErrorCode.STORE_NOT_FOUND, "No such store: " + storeId);
    }

    public static DomainException outOfArea(String zip, String serviceType) {
        return new DomainException(ErrorCode.OUT_OF_AREA,
                "No store serves ZIP " + zip + " for " + serviceType);
    }

    public static DomainException serviceNotOffered(String storeId, String serviceType) {
        return new DomainException(ErrorCode.SERVICE_NOT_OFFERED,
                "Store " + storeId + " does not offer " + serviceType);
    }

    public static DomainException storeClosed(String storeId, String date) {
        return new DomainException(ErrorCode.STORE_CLOSED,
                "Store " + storeId + " is closed for the requested window on " + date);
    }
}
