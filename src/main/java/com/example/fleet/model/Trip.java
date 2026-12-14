package com.example.fleet.model;

import jakarta.persistence.*;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * JPA-сущность "Рейс" (поездка). Хранится в таблице "trips".
 * Связывает водителя, автомобиль и временной интервал поездки.
 */
@Entity
@Table(name = "trips")
public class Trip {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Многие рейсы могут относиться к одному водителю (внешний ключ driver_id)
    @ManyToOne(optional = false)
    private Driver driver;

    // Многие рейсы могут выполняться на одном автомобиле (внешний ключ vehicle_id)
    @ManyToOne(optional = false)
    private Vehicle vehicle;

    // Дата и время начала рейса
    @Column(nullable = false)
    private LocalDateTime startTime;

    // Дата и время завершения рейса (пока рейс не завершен, значение равно null)
    private LocalDateTime endTime;
    private LocalDateTime expectedEnd;
    private Integer drivingMinutes;

    public Integer getDrivingMinutes() { return drivingMinutes; }
    public void setDrivingMinutes(Integer minutes) { drivingMinutes = minutes; }

    public LocalDateTime getExpectedEnd() { return expectedEnd; }
    public void setExpectedEnd(LocalDateTime expectedEnd) { this.expectedEnd = expectedEnd; }

    @Column(length = 1000)
    private String endReason;
    private String returnMethod;
    private LocalDateTime driverReturnedAt;

    public String getReturnMethod() { return returnMethod; }
    public LocalDateTime getDriverReturnedAt() { return driverReturnedAt; }
    public void confirmReturn(String method, LocalDateTime time) {
        if (endReason == null || !id.equals(driver.getReturnTripId()) || time.isBefore(endTime))
            throw new IllegalStateException("Проверьте время поломки и статус водителя");
        if (method == null || method.isBlank() || method.strip().length() > 255)
            throw new IllegalArgumentException("Укажите способ возвращения водителя");
        returnMethod = method.strip();
        driverReturnedAt = time;
        driver.setReturnTripId(null);
    }

    public Trip() {}

    public Trip(Driver driver, Vehicle vehicle, LocalDateTime startTime) {
        this.driver = driver;
        this.vehicle = vehicle;
        this.startTime = startTime;
    }

    /**
     * Вычисляет продолжительность завершенного рейса в полных часах (для отчета по выработке водителей).
     */
    public long getDurationHours() {
        if (startTime == null || endTime == null) return 0;
        return Duration.between(startTime, endTime).toHours();
    }

    public Long getId() { return id; }
    public Driver getDriver() { return driver; }
    public Vehicle getVehicle() { return vehicle; }
    public LocalDateTime getStartTime() { return startTime; }
    public LocalDateTime getEndTime() { return endTime; }
    public String getEndReason() { return endReason; }
    public void setEndReason(String endReason) { this.endReason = endReason; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }
}
