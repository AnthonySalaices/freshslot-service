package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.WeatherPutRequest;
import dev.freshslot.service.api.v2.dto.V2Dtos.WeatherStateView;
import dev.freshslot.service.cache.V2CacheInvalidator;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.flight.WeatherCondition;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.persistence.v2.DatabaseWeatherSource;
import dev.freshslot.service.persistence.v2.WeatherStateEntity;
import dev.freshslot.service.time.RequestClock;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The durable weather admin surface (TECH-SPEC §2.10): PUT writes the
 * {@code weather_state} source PRD 8's gate reads, then synchronously evicts
 * the store's DRONE_DELIVERY availability keys — post-write, pre-response
 * (R-16d); other types' entries at the store survive (AC-16.7). GET reports
 * the state (absent row = the CLEAR default). The per-request X-Test-Weather
 * override never comes through here — it lives on {@code RequestWeather} and
 * touches neither the durable state nor the cache.
 */
@RestController
public class WeatherAdminController {

    private final DatabaseWeatherSource weather;
    private final StoreCatalogV2 catalog;
    private final RequestClock clock;
    private final V2CacheInvalidator invalidator;

    public WeatherAdminController(DatabaseWeatherSource weather, StoreCatalogV2 catalog,
                                  RequestClock clock, V2CacheInvalidator invalidator) {
        this.weather = weather;
        this.catalog = catalog;
        this.clock = clock;
        this.invalidator = invalidator;
    }

    @PutMapping("/v2/admin/weather/{storeId}")
    public WeatherStateView put(@PathVariable("storeId") String storeId,
                                @RequestBody(required = false) WeatherPutRequest request) {
        requireStore(storeId);
        if (request == null || request.condition() == null || request.condition().isBlank()) {
            throw DomainException.validation("Body field 'condition' is required");
        }
        WeatherCondition condition = WeatherCondition.parse(request.condition())
                .orElseThrow(() -> DomainException.validation(
                        "Body field 'condition' must be one of the known weather conditions"));
        WeatherStateEntity state = weather.put(storeId, condition, clock.now());
        invalidator.evictDroneAvailability(storeId); // R-16d: before the success response
        return WeatherStateView.of(storeId, condition.name(), state);
    }

    @GetMapping("/v2/admin/weather/{storeId}")
    public WeatherStateView get(@PathVariable("storeId") String storeId) {
        requireStore(storeId);
        WeatherStateEntity state = weather.stateFor(storeId).orElse(null);
        String condition = state == null ? WeatherCondition.CLEAR.name() : state.condition();
        return WeatherStateView.of(storeId, condition, state);
    }

    private void requireStore(String storeId) {
        catalog.byId(storeId).orElseThrow(() -> DomainException.storeNotFound(storeId));
    }
}
