package com.example.fleet.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;

/**
 * JPA-сущность "Водитель". Хранится в таблице "drivers".
 */
@Entity
@Table(name = "drivers")
public class Driver {
    public static final ZoneId FLEET_ZONE = ZoneId.of("Europe/Minsk");
    // Первичный ключ (ID), генерируется базой данных автоматически (Auto-Increment)
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ФИО водителя (обязательное поле в БД: NOT NULL)
    @Column(nullable = false)
    private String fullName;

    // Флаг занятости: true — водитель сейчас в рейсе (не может взять вторую машину одновременно)
    private boolean busy = false;

    @Embedded
    private CargoPermit cargoPermit;

    public CargoPermit getCargoPermit() { return cargoPermit; }
    public void setCargoPermit(CargoPermit permit) { this.cargoPermit = permit; }

    @Version
    private long version;

    @Enumerated(EnumType.STRING)
    private DriverAbsence absence;
    private LocalDateTime unavailableUntil;

    // Набор открытых категорий прав у водителя (связь 1-ко-многим через отдельную таблицу driver_categories).
    // FetchType.EAGER загружает категории сразу вместе с водителем.
    @ElementCollection(targetClass = VehicleCategory.class, fetch = FetchType.EAGER)
    @CollectionTable(name = "driver_categories", joinColumns = @JoinColumn(name = "driver_id"))
    @Enumerated(EnumType.STRING) // Храним названия категорий строкой ("CAR", "TRUCK"), а не числом
    private Set<VehicleCategory> categories;

    // Пустой конструктор обязателен для работы Hibernate (JPA)
    public Driver() {}

    public Driver(String fullName, Set<VehicleCategory> categories) {
        this.fullName = fullName;
        this.categories = categories != null ? new HashSet<>(categories) : new HashSet<>();
    }

    public Long getId() { return id; }
    public String getFullName() { return fullName; }
    public boolean isBusy() { return busy; }
    public void setBusy(boolean busy) { this.busy = busy; }
    public DriverAbsence getAbsence() { return absence; }
    public LocalDateTime getUnavailableUntil() { return unavailableUntil; }

    public DriverAbsence getCurrentAbsence() {
        return unavailableUntil != null && LocalDateTime.now(FLEET_ZONE).isBefore(unavailableUntil) ? absence : null;
    }

    public void setAbsence(DriverAbsence absence, LocalDateTime until) {
        this.absence = absence;
        this.unavailableUntil = until;
    }

    public Set<VehicleCategory> getCategories() { return categories; }
}
