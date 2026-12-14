package com.example.fleet.repository;

import com.example.fleet.model.DriverPeriod;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface DriverPeriodRepository extends JpaRepository<DriverPeriod, Long> {
    List<DriverPeriod> findByDriver_Id(Long id);
}
