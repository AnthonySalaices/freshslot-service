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

    public static DomainException poolExhausted(String detail) {
        return new DomainException(ErrorCode.POOL_EXHAUSTED,
                "Resource pool is exhausted for " + detail);
    }

    public static DomainException crossTypeReschedule(String from, String to) {
        return new DomainException(ErrorCode.CROSS_TYPE_RESCHEDULE,
                "A reservation's service type is fixed for life: cannot move " + from + " to " + to);
    }

    public static DomainException payloadExceeded(Object payloadLbs) {
        return new DomainException(ErrorCode.PAYLOAD_EXCEEDED,
                "Payload " + payloadLbs + " lbs exceeds the 5.00 lbs drone maximum");
    }

    public static DomainException outOfRange(Object distanceMiles) {
        return new DomainException(ErrorCode.OUT_OF_RANGE,
                "Dropoff is " + distanceMiles + " mi from the store, beyond the 10.00 mi drone range");
    }

    public static DomainException weatherGrounded(String storeId, String condition) {
        return new DomainException(ErrorCode.WEATHER_GROUNDED,
                "Drones at store " + storeId + " are grounded today: " + condition);
    }

    public static DomainException rxLimit(String customerId) {
        return new DomainException(ErrorCode.RX_LIMIT,
                "Customer " + customerId + " already has an active controlled-substance order");
    }

    public static DomainException rxRescheduleForbidden(String reservationId) {
        return new DomainException(ErrorCode.RX_RESCHEDULE_FORBIDDEN,
                "Controlled-substance reservations never reschedule (cancel and rebook): " + reservationId);
    }

    public static DomainException controlledHorizonExceeded(int horizonDays) {
        return new DomainException(ErrorCode.HORIZON_EXCEEDED,
                "Controlled-substance orders may be booked at most " + horizonDays + " days ahead, both tiers");
    }

    public static DomainException onDemandTodayOnly(String windowId) {
        return new DomainException(ErrorCode.HORIZON_EXCEEDED,
                "ON_DEMAND windows are bookable only for the store-local today: " + windowId);
    }

    public static DomainException holdNotFound(String holdId) {
        return new DomainException(ErrorCode.HOLD_NOT_FOUND, "No such hold: " + holdId);
    }

    public static DomainException holdExpired(String holdId) {
        return new DomainException(ErrorCode.HOLD_EXPIRED,
                "Hold has expired and its capacity is released: " + holdId);
    }

    public static DomainException holdAlreadyConfirmed(String holdId) {
        return new DomainException(ErrorCode.HOLD_ALREADY_CONFIRMED,
                "Hold is already confirmed: " + holdId);
    }

    public static DomainException idempotencyConflict(String detail) {
        return new DomainException(ErrorCode.IDEMPOTENCY_CONFLICT, detail);
    }

    public static DomainException windowNotFull(String windowId) {
        return new DomainException(ErrorCode.WINDOW_NOT_FULL,
                "Waitlists open only when the window is full: " + windowId);
    }

    public static DomainException waitlistFull(String windowId) {
        return new DomainException(ErrorCode.WAITLIST_FULL,
                "Waitlist is at its maximum depth for window: " + windowId);
    }

    public static DomainException alreadyWaitlisted(String customerId, String windowId) {
        return new DomainException(ErrorCode.ALREADY_WAITLISTED,
                "Customer " + customerId + " is already waitlisted for window: " + windowId);
    }

    public static DomainException waitlistNotFound(String waitlistId) {
        return new DomainException(ErrorCode.WAITLIST_NOT_FOUND, "No such waitlist entry: " + waitlistId);
    }

    public static DomainException snapshotNotFound(String snapshotId) {
        return new DomainException(ErrorCode.SNAPSHOT_NOT_FOUND, "No such snapshot: " + snapshotId);
    }

    public static DomainException orderTooLarge(long itemCount) {
        return new DomainException(ErrorCode.ORDER_TOO_LARGE,
                "A basket of " + itemCount + " items cannot be picked and dispatched"
                        + " within any ON_DEMAND window (90 items maximum)");
    }
}
