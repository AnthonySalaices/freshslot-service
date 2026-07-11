package dev.freshslot.service.domain.pool;

import java.util.Optional;

/**
 * The pool vocabulary of PRD 7 R-7b. The database stores pool types as plain
 * strings ({@code resource_pools.pool_type}, {@code pool_hours.pool_type});
 * this enum layers type safety on top without renaming a single stored value —
 * {@link #name()} IS the database value.
 *
 * <p>DRIVER pools exist for reporting and snapshots only: they never gate a
 * booking, because v1 DELIVERY/PICKUP capacity semantics are frozen (PRD 3).
 */
public enum PoolType {
    DRONE,
    COURIER,
    PHARMACIST,
    BAY,
    DRIVER;

    public static Optional<PoolType> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
