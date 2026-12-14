package com.example.fleet.repository;

import com.example.fleet.model.TripPlan;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TripPlanRepository extends JpaRepository<TripPlan, Long> {
    List<TripPlan> findByDriverId(Long driverId);
    boolean existsByVehicleId(Long vehicleId);
    List<TripPlan> findByDriverIdOrVehicleId(Long driverId, Long vehicleId);
}
