package com.example.fleet.repository;

import com.example.fleet.model.Trip;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * Репозиторий для работы с таблицей рейсов ("trips").
 */
public interface TripRepository extends JpaRepository<Trip, Long> {
    Optional<Trip> findByDriverIdAndEndTimeIsNull(Long driverId);
    Optional<Trip> findByVehicleIdAndEndTimeIsNull(Long vehicleId);
    Optional<Trip> findFirstByVehicleIdAndEndTimeIsNotNullOrderByEndTimeDesc(Long vehicleId);
}
