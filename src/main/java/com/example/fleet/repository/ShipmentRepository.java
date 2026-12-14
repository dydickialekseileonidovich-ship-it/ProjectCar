package com.example.fleet.repository;

import com.example.fleet.model.Shipment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ShipmentRepository extends JpaRepository<Shipment, Long> {
    java.util.Optional<Shipment> findByPlan_Id(Long planId);
}
