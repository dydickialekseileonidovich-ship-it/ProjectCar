package com.example.fleet.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
public class DriverPeriod {
    public enum Kind { SHIFT, REST, VACATION }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(optional = false)
    private Driver driver;
    @Enumerated(EnumType.STRING) @Column(nullable = false)
    private Kind kind;
    @Column(nullable = false)
    private LocalDateTime startTime;
    @Column(nullable = false)
    private LocalDateTime endTime;

    private String location;

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    protected DriverPeriod() {}

    public DriverPeriod(Driver driver, Kind kind, LocalDateTime start, LocalDateTime end) {
        this.driver = driver;
        this.kind = kind;
        this.startTime = start;
        this.endTime = end;
    }

    public Long getId() { return id; }
    public Long getDriverId() { return driver.getId(); }
    public Kind getKind() { return kind; }
    public LocalDateTime getStartTime() { return startTime; }
    public LocalDateTime getEndTime() { return endTime; }
}
