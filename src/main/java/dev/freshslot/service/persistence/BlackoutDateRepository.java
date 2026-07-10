package dev.freshslot.service.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;

public interface BlackoutDateRepository extends JpaRepository<BlackoutDateEntity, LocalDate> {
}
