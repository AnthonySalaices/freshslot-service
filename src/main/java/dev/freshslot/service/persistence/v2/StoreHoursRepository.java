package dev.freshslot.service.persistence.v2;

import org.springframework.data.jpa.repository.JpaRepository;

public interface StoreHoursRepository extends JpaRepository<StoreHoursEntity, StoreHoursEntity.Key> {
}
