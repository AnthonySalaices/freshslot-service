package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;

public interface StoreHolidayOverrideRepository
        extends JpaRepository<StoreHolidayOverrideEntity, StoreHolidayOverrideEntity.Key> {
}
