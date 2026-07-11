package dev.freshslot.service.persistence.v2;

import dev.freshslot.service.domain.flight.WeatherCondition;
import dev.freshslot.service.domain.flight.WeatherSource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * The durable {@link WeatherSource}: reads {@code weather_state}, absent row
 * means CLEAR. The admin endpoint is the only writer (PRD 8 R-8e); writes are
 * plain upserts in their own transaction — weather is configuration-shaped
 * state, not a contended counter, so no guard is needed.
 */
@Component
public class DatabaseWeatherSource implements WeatherSource {

    private final WeatherStateRepository repository;

    public DatabaseWeatherSource(WeatherStateRepository repository) {
        this.repository = repository;
    }

    @Override
    public WeatherCondition forStore(String storeId) {
        return repository.findById(storeId)
                .flatMap(state -> WeatherCondition.parse(state.condition()))
                .orElse(WeatherCondition.CLEAR);
    }

    /** The admin write: create or update the store's condition. */
    @Transactional
    public WeatherStateEntity put(String storeId, WeatherCondition condition, Instant at) {
        WeatherStateEntity state = repository.findById(storeId)
                .orElseGet(() -> new WeatherStateEntity(storeId, condition.name(), at));
        state.changeTo(condition.name(), at);
        return repository.save(state);
    }

    /** The raw row, for the admin GET's updatedAt; empty means default CLEAR. */
    public Optional<WeatherStateEntity> stateFor(String storeId) {
        return repository.findById(storeId);
    }
}
