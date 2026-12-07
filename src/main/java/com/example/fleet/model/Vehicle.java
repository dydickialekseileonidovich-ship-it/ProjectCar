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

    @Embedded
    private CargoPermit cargoPermit;

    public CargoPermit getCargoPermit() { return cargoPermit; }
    public void setCargoPermit(CargoPermit permit) { this.cargoPermit = permit; }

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
        return maintenanceStartedAt != null && status == VehicleStatus.NEEDS_MAINTENANCE
                ? VehicleStatus.UNDER_MAINTENANCE : status;
    }
    public LocalDateTime getMaintenanceStartedAt() { return maintenanceStartedAt; }
    public void startMaintenance(LocalDateTime time) { maintenanceStartedAt = time; }
    public void setStatus(VehicleStatus status) { this.status = status; maintenanceStartedAt = null; }
}
