package com.example.fleet.service;

import com.example.fleet.model.*;
import com.example.fleet.repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Основной сервис бизнес-логики управления автопарком.
 * Отвечает за проверку правил выдачи автомобилей, завершения рейсов, заправки в пути, проведения ТО и построения отчетов.
 */
@Service
public class FleetService {

    private final DriverRepository driverRepo;
    private final VehicleRepository vehicleRepo;
    private final TripRepository tripRepo;
    private final MaintenanceRepository maintenanceRepo;
    private final EntityManager entityManager;

    // Внедрение зависимостей (Dependency Injection) через конструктор
    public FleetService(DriverRepository driverRepo, VehicleRepository vehicleRepo,
                        TripRepository tripRepo, MaintenanceRepository maintenanceRepo, EntityManager entityManager) {
        this.driverRepo = driverRepo;
        this.vehicleRepo = vehicleRepo;
        this.tripRepo = tripRepo;
        this.maintenanceRepo = maintenanceRepo;
        this.entityManager = entityManager;
    }

    /**
     * Выход автомобиля в рейс.
     * @Transactional гарантирует атомарность: все обновления в БД выполнятся вместе либо откатятся при ошибке.
     */
    @Transactional
    public Trip startTrip(Long driverId, Long vehicleId, LocalDateTime startTime) {
        Driver driver = driverRepo.findById(driverId)
                .orElseThrow(() -> new IllegalArgumentException("Водитель не найден"));
        Vehicle vehicle = findVehicle(vehicleId);

        // ПРОВЕРКА ПРАВИЛА №1: Один водитель не может управлять несколькими авто одновременно
        if (driver.isBusy()) {
            throw new IllegalStateException("Водитель уже находится в другом рейсе!");
        }
        DriverAbsence absence = driver.getCurrentAbsence();
        if (absence != null) {
            String status = absence == DriverAbsence.VACATION ? "в отпуске" : "на отдыхе";
            throw new IllegalStateException("Водитель " + status + " до " + driver.getUnavailableUntil());
        }
        // ПРОВЕРКА ПРАВИЛА №2: У водителя должна быть открыта категория прав для данного вида ТС
        if (!driver.getCategories().contains(vehicle.getCategory())) {
            throw new IllegalStateException("У водителя нет нужной категории прав: " + vehicle.getCategory());
        }
        // ПРОВЕРКА ПРАВИЛА №3: Автомобиль должен быть свободен и обслужен (статус AVAILABLE)
        if (vehicle.getStatus() != VehicleStatus.AVAILABLE) {
            throw new IllegalStateException("Автомобиль недоступен для выпуска в рейс");
        }

        driver.setBusy(true);
        vehicle.setStatus(VehicleStatus.IN_USE);

        driverRepo.save(driver);
        vehicleRepo.save(vehicle);

        return tripRepo.save(new Trip(driver, vehicle, startTime));
    }

    /**
     * Завершение рейса и возврат автомобиля в автопарк.
     */
    @Transactional
    public Trip finishTrip(Long tripId, LocalDateTime endTime) {
        Trip trip = tripRepo.findById(tripId)
                .orElseThrow(() -> new IllegalArgumentException("Рейс не найден"));

        return closeTrip(trip, endTime, null, VehicleStatus.NEEDS_MAINTENANCE);
    }

    private Trip closeTrip(Trip trip, LocalDateTime endTime, String reason, VehicleStatus nextStatus) {
        if (trip.getEndTime() != null) {
            throw new IllegalStateException("Рейс уже завершён");
        }
        if (endTime.isBefore(trip.getStartTime())) {
            throw new IllegalArgumentException("Время окончания не может быть раньше времени начала рейса");
        }
        trip.setEndTime(endTime);
        trip.setEndReason(reason);
        trip.getDriver().setBusy(false);
        trip.getVehicle().setStatus(nextStatus);
        return trip;
    }

    @Transactional
    public Driver setDriverAbsence(Long driverId, DriverAbsence absence, LocalDateTime until) {
        Driver driver = driverRepo.findById(driverId)
                .orElseThrow(() -> new IllegalArgumentException("Водитель не найден"));
        if (driver.isBusy()) {
            throw new IllegalStateException("Водитель находится в рейсе");
        }
        if (absence != null && (until == null || !until.isAfter(LocalDateTime.now(Driver.FLEET_ZONE)))) {
            throw new IllegalArgumentException("Укажите будущие дату и время окончания");
        }
        driver.setAbsence(absence, absence == null ? null : until);
        return driver;
    }

    @Transactional
    public MaintenanceRecord performMaintenance(Long vehicleId, String description, LocalDateTime time) {
        return performMaintenance(vehicleId, description, time, null);
    }

    @Transactional
    public MaintenanceRecord performMaintenance(Long vehicleId, String description, LocalDateTime time,
                                                MaintenanceAction action) {
        Vehicle vehicle = findVehicle(vehicleId);
        if (vehicle.getStatus() == VehicleStatus.WRITTEN_OFF) {
            throw new IllegalStateException("Автомобиль списан");
        }
        if (action == null) {
            action = vehicle.getStatus() == VehicleStatus.IN_USE
                    ? MaintenanceAction.ROADSIDE_REPAIR : MaintenanceAction.BASE_SERVICE;
        }
        description = requireDescription(description);
        if (action != MaintenanceAction.BASE_SERVICE && action != MaintenanceAction.CONFIRM_SERVICE) {
            Trip trip = activeTrip(vehicle);
            if (time.isBefore(trip.getStartTime())) {
                throw new IllegalArgumentException("Время путевых работ не может быть раньше начала рейса");
            }
            String prefix = switch (action) {
                case REFUEL -> "[В рейсе] Дозаправка: ";
                case ROADSIDE_REPAIR -> "[В рейсе] Ремонт: ";
                case BREAKDOWN -> "[Рейс прерван] Поломка: ";
                default -> throw new IllegalArgumentException("Неизвестный вид путевых работ");
            };
            if (action == MaintenanceAction.BREAKDOWN) {
                closeTrip(trip, time, description, VehicleStatus.NEEDS_MAINTENANCE);
            } else {
                entityManager.lock(vehicle, LockModeType.OPTIMISTIC_FORCE_INCREMENT);
            }
            return maintenanceRepo.save(new MaintenanceRecord(vehicle, time, prefix + description));
        }

        boolean confirming = action == MaintenanceAction.CONFIRM_SERVICE;
        VehicleStatus required = confirming ? VehicleStatus.UNDER_MAINTENANCE : VehicleStatus.NEEDS_MAINTENANCE;
        if (vehicle.getStatus() != required) {
            throw new IllegalStateException(confirming ? "Автомобиль не находится на ТО" : "Автомобиль не ожидает постановки на ТО");
        }
        DayOfWeek day = time.getDayOfWeek();
        int hour = time.getHour();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY || hour < 8 || hour >= 17) {
            throw new IllegalStateException("Обслуживание на базе проводится только в будние дни с 08:00 до 17:00");
        }
        checkAfterLastTrip(vehicle, time);
        if (confirming) {
            if (time.isBefore(vehicle.getMaintenanceStartedAt())) {
                throw new IllegalArgumentException("Завершение ТО не может быть раньше его начала");
            }
            vehicle.setStatus(VehicleStatus.AVAILABLE);
        } else {
            vehicle.startMaintenance(time);
        }
        String event = confirming ? "[ТО пройдено] " : "[Постановка на ТО] ";
        return maintenanceRepo.save(new MaintenanceRecord(vehicle, time, event + description));
    }

    @Transactional
    public MaintenanceRecord writeOffVehicle(Long vehicleId, String reason, LocalDateTime time) {
        Vehicle vehicle = findVehicle(vehicleId);
        if (vehicle.getStatus() == VehicleStatus.WRITTEN_OFF) {
            throw new IllegalStateException("Автомобиль уже списан");
        }
        reason = requireDescription(reason);
        if (vehicle.getStatus() == VehicleStatus.IN_USE) {
            closeTrip(activeTrip(vehicle), time, reason, VehicleStatus.WRITTEN_OFF);
        } else {
            checkAfterLastTrip(vehicle, time);
            vehicle.setStatus(VehicleStatus.WRITTEN_OFF);
        }
        return maintenanceRepo.save(new MaintenanceRecord(vehicle, time, "[Списание] " + reason));
    }

    private Vehicle findVehicle(Long vehicleId) {
        return vehicleRepo.findById(vehicleId)
                .orElseThrow(() -> new IllegalArgumentException("Автомобиль не найден"));
    }

    private Trip activeTrip(Vehicle vehicle) {
        return tripRepo.findByVehicleIdAndEndTimeIsNull(vehicle.getId())
                .orElseThrow(() -> new IllegalStateException("У автомобиля нет активного рейса"));
    }

    private void checkAfterLastTrip(Vehicle vehicle, LocalDateTime time) {
        tripRepo.findFirstByVehicleIdAndEndTimeIsNotNullOrderByEndTimeDesc(vehicle.getId())
                .filter(trip -> time.isBefore(trip.getEndTime()))
                .ifPresent(trip -> {
                    throw new IllegalArgumentException("Указанное время не может быть раньше окончания последнего рейса");
                });
    }

    private String requireDescription(String description) {
        if (description == null || description.isBlank() || description.strip().length() > 1000) {
            throw new IllegalArgumentException("Введите описание длиной от 1 до 1000 символов");
        }
        return description.strip();
    }

    /**
     * Отчет №1: Суммарное отработанное время по каждому водителю (в часах).
     */
    public Map<String, Long> getDriverWorkHoursReport() {
        return tripRepo.findAll().stream()
                .filter(t -> t.getEndTime() != null)
                .collect(Collectors.groupingBy(
                        t -> t.getDriver().getFullName(),
                        Collectors.summingLong(Trip::getDurationHours)
                ));
    }

    /**
     * Отчет №2: Интенсивность использования автомобилей (количество совершенных поездок по каждому авто).
     */
    public Map<String, Long> getVehicleUsageReport() {
        return tripRepo.findAll().stream()
                .collect(Collectors.groupingBy(
                        t -> t.getVehicle().getModel() + " (" + t.getVehicle().getLicensePlate() + ")",
                        Collectors.counting()
                ));
    }
}
