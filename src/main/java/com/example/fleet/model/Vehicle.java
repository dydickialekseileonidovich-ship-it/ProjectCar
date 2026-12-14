package com.example.fleet.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * JPA-сущность "Автомобиль". Хранится в таблице "vehicles".
 */
@Entity
@Table(name = "vehicles")
public class Vehicle {
    // Первичный ключ (ID) автомобиля
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private long version;

    // Государственный регистрационный номер (уникальный, не может быть пустым)
    @Column(unique = true, nullable = false)
    private String licensePlate;

    // Марка и модель автомобиля (например, "Volvo FH16")
    @Column(nullable = false)
    private String model;

    // Категория ТС, которая требуется от водителя для управления этим автомобилем
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private VehicleCategory category;

    // Текущий статус автомобиля (по умолчанию новый автомобиль свободен — AVAILABLE)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private VehicleStatus status = VehicleStatus.AVAILABLE;

    // Пустой конструктор для JPA/Hibernate
    private LocalDateTime maintenanceStartedAt;

    private Long inspectionTripId;
    private Long towTripId;
    private LocalDateTime towedAt;
    private java.time.LocalDate serviceDue;
    private Long recommendationId;

    public Long getInspectionTripId() { return inspectionTripId; }
    public void setInspectionTripId(Long id) { inspectionTripId = id; }
    public Long getTowTripId() { return towTripId; }
    public void setTowTripId(Long id) { towTripId = id; }
    public LocalDateTime getTowedAt() { return towedAt; }
    public void setTowedAt(LocalDateTime time) { towedAt = time; }
    public java.time.LocalDate getServiceDue() { return serviceDue; }
    public void setServiceDue(java.time.LocalDate due) { serviceDue = due; }
    public boolean serviceDueOn(java.time.LocalDate day) {
        return serviceDue != null && !day.isBefore(serviceDue);
    }

    public Long getRecommendationId() { return recommendationId; }
    public void setRecommendationId(Long id) { recommendationId = id; }

    public Vehicle() {}

    public Vehicle(String licensePlate, String model, VehicleCategory category) {
        this.licensePlate = licensePlate;
        this.model = model;
        this.category = category;
    }

    public Long getId() { return id; }
    public String getLicensePlate() { return licensePlate; }
    public String getModel() { return model; }
    public VehicleCategory getCategory() { return category; }
    public VehicleStatus getStatus() {
        if (towTripId != null) return VehicleStatus.AWAITING_TOW;
        if (inspectionTripId != null) return VehicleStatus.WAITING_INSPECTION;
        if (status == VehicleStatus.AVAILABLE && serviceDueOn(java.time.LocalDate.now(Driver.FLEET_ZONE)))
            return VehicleStatus.NEEDS_MAINTENANCE;
        if (recommendationId != null) return VehicleStatus.WRITE_OFF_PENDING;
        return maintenanceStartedAt != null && status == VehicleStatus.NEEDS_MAINTENANCE
                ? VehicleStatus.UNDER_MAINTENANCE : status;
    }
    public LocalDateTime getMaintenanceStartedAt() { return maintenanceStartedAt; }
    public void startMaintenance(LocalDateTime time) { status = VehicleStatus.NEEDS_MAINTENANCE; maintenanceStartedAt = time; }
    public void setStatus(VehicleStatus status) { this.status = status; maintenanceStartedAt = null; }
}
