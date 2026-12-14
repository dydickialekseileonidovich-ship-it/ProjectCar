package com.example.fleet.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "trip_plans")
public class TripPlan {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(optional = false)
    private Driver driver;
    @ManyToOne(optional = false)
    private Vehicle vehicle;
    @Column(nullable = false)
    private LocalDateTime startTime;
    @Column(nullable = false)
    private LocalDateTime expectedEnd;
    private Integer drivingMinutes;

    public Integer getDrivingMinutes() { return drivingMinutes; }
    public void setDrivingMinutes(Integer minutes) { drivingMinutes = minutes; }

    protected TripPlan() {}

    public TripPlan(Driver driver, Vehicle vehicle, LocalDateTime startTime, LocalDateTime expectedEnd) {
        this.driver = driver;
        this.vehicle = vehicle;
        this.startTime = startTime;
        this.expectedEnd = expectedEnd;
    }

    public Long getId() { return id; }
    public Driver getDriver() { return driver; }
    public Vehicle getVehicle() { return vehicle; }
    public LocalDateTime getStartTime() { return startTime; }
    public LocalDateTime getExpectedEnd() { return expectedEnd; }
}
