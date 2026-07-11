package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * The durable weather source (TECH-SPEC §4.11): one row per store, written
 * only by the admin endpoint. An absent row means CLEAR — the default source —
 * so nothing is seeded here. The per-request X-Test-Weather override never
 * touches this table.
 */
@Entity
@Table(name = "weather_state")
public class WeatherStateEntity {

    @Id
    @Column(name = "store_id", length = 16)
    private String storeId;

    @Column(nullable = false, length = 16)
    private String condition;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected WeatherStateEntity() {
    }

    public WeatherStateEntity(String storeId, String condition, Instant updatedAt) {
        this.storeId = storeId;
        this.condition = condition;
        this.updatedAt = updatedAt;
    }

    public String storeId() {
        return storeId;
    }

    public String condition() {
        return condition;
    }

    public Instant updatedAt() {
        return updatedAt;
    }

    public void changeTo(String condition, Instant at) {
        this.condition = condition;
        this.updatedAt = at;
    }
}
