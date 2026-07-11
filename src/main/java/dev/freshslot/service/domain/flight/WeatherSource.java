package dev.freshslot.service.domain.flight;

/**
 * The injectable weather truth, mirror image of the clock stack (TECH-SPEC §7):
 * the durable implementation reads the admin-writable {@code weather_state}
 * table; {@code RequestWeather} layers the per-request test override on top.
 */
public interface WeatherSource {

    /** The effective condition for a store; absent state means CLEAR. */
    WeatherCondition forStore(String storeId);
}
