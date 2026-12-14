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
    private final TripPlanRepository plans;

    // Внедрение зависимостей (Dependency Injection) через конструктор
    public FleetService(DriverRepository driverRepo, VehicleRepository vehicleRepo,
                        TripRepository tripRepo, MaintenanceRepository maintenanceRepo, EntityManager entityManager,
                        TripPlanRepository plans) {
        this.plans = plans;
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
        if (driver.getReturnTripId() != null)
            throw new IllegalStateException("Сначала подтвердите возвращение водителя на базу");
        if (driver.isBusy()) {
            throw new IllegalStateException("Водитель уже находится в другом рейсе!");
        }
        DriverAbsence absence = driver.getCurrentAbsence();
        if (absence != null) {
            String status = absence == DriverAbsence.VACATION ? "в отпуске" : "на отдыхе";
            throw new IllegalStateException("Водитель " + status + " до " + driver.getUnavailableUntil());
        }
        // ПРОВЕРКА ПРАВИЛА №2: У водителя должна быть открыта категория прав для данного вида ТС
        if (vehicle.getCategory() != VehicleCategory.TRUCK || !driver.getCategories().contains(vehicle.getCategory())) {
            throw new IllegalStateException("У водителя нет нужной категории прав: " + vehicle.getCategory());
        }
        // ПРОВЕРКА ПРАВИЛА №3: Автомобиль должен быть свободен и обслужен (статус AVAILABLE)
        if (vehicle.getStatus() != VehicleStatus.AVAILABLE || vehicle.serviceDueOn(startTime.toLocalDate())) {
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

        closeTrip(trip, endTime, null, VehicleStatus.NEEDS_MAINTENANCE);
        trip.getVehicle().setInspectionTripId(tripId);
        return trip;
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
        if (driver.getReturnTripId() != null)
            throw new IllegalStateException("Сначала подтвердите возвращение водителя на базу");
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
        if (vehicle.getStatus() == VehicleStatus.WRITE_OFF_PENDING)
            throw new IllegalStateException("Сначала рассмотрите заключение механика");
        if (action == MaintenanceAction.REQUEST_INSPECTION) {
            if (vehicle.getStatus() != VehicleStatus.AVAILABLE)
                throw new IllegalStateException("Направить на осмотр можно только свободный автомобиль");
            checkAfterLastTrip(vehicle, time);
            vehicle.setStatus(VehicleStatus.NEEDS_MAINTENANCE);
            return maintenanceRepo.save(new MaintenanceRecord(vehicle, time, "[На осмотр] " + requireDescription(description)));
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
                trip.getDriver().setReturnTripId(trip.getId());
                vehicle.setTowTripId(trip.getId());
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
        if (vehicle.getTowedAt() != null && time.isBefore(vehicle.getTowedAt()))
            throw new IllegalArgumentException("Машина ещё не была доставлена на базу");
        if (confirming) {
            if (time.isBefore(vehicle.getMaintenanceStartedAt())) {
                throw new IllegalArgumentException("Завершение ТО не может быть раньше его начала");
            }
            vehicle.setServiceDue(time.toLocalDate().plusMonths(serviceInterval()));
            vehicle.setTowedAt(null);
            vehicle.setStatus(VehicleStatus.AVAILABLE);
        } else {
            vehicle.startMaintenance(time);
        }
        String event = confirming ? "[ТО пройдено] " : "[Постановка на ТО] ";
        return maintenanceRepo.save(new MaintenanceRecord(vehicle, time, event + description));
    }

    @Transactional
    public MaintenanceRecord confirmTow(Long tripId) {
        Trip trip = tripRepo.findById(tripId).orElseThrow(() -> new IllegalArgumentException("Рейс не найден"));
        Vehicle vehicle = trip.getVehicle();
        var now = LocalDateTime.now(Driver.FLEET_ZONE);
        if (!tripId.equals(vehicle.getTowTripId()) || now.isBefore(trip.getEndTime()))
            throw new IllegalStateException("Проверьте время поломки и статус эвакуации");
        vehicle.setTowTripId(null);
        vehicle.setTowedAt(now.truncatedTo(java.time.temporal.ChronoUnit.MINUTES));
        return maintenanceRepo.save(new MaintenanceRecord(vehicle, now, "[Эвакуация] Машина на базе · рейс № " + tripId));
    }

    @Transactional
    public MaintenanceRecord inspect(Long vehicleId, Long tripId, boolean passed, String note, String mechanic) {
        Vehicle vehicle = findVehicle(vehicleId);
        if (!tripId.equals(vehicle.getInspectionTripId()))
            throw new IllegalStateException("Автомобиль не ожидает осмотра по этому рейсу");
        var now = LocalDateTime.now(Driver.FLEET_ZONE);
        checkAfterLastTrip(vehicle, now);
        String result = passed ? "Исправен" : "Неисправность — " + requireDescription(note);
        vehicle.setInspectionTripId(null);
        if (passed && !vehicle.serviceDueOn(now.toLocalDate())) vehicle.setStatus(VehicleStatus.AVAILABLE);
        return maintenanceRepo.save(new MaintenanceRecord(vehicle, now,
                "[Осмотр] " + mechanic + " · рейс № " + tripId + " · " + result));
    }

    public int serviceInterval() {
        var settings = entityManager.find(ServiceSettings.class, 1L);
        return (settings == null ? new ServiceSettings() : settings).getIntervalMonths();
    }

    @Transactional
    public ServiceSettings changeInterval(int months) {
        var settings = entityManager.find(ServiceSettings.class, 1L);
        if (settings == null) {
            settings = new ServiceSettings();
            entityManager.persist(settings);
        }
        settings.setIntervalMonths(months);
        return settings;
    }

    @Transactional
    public MaintenanceRecord planService(Long vehicleId, java.time.LocalDate due) {
        Vehicle vehicle = findVehicle(vehicleId);
        var now = LocalDateTime.now(Driver.FLEET_ZONE);
        if (vehicle.getStatus() != VehicleStatus.AVAILABLE || due.isBefore(now.toLocalDate()))
            throw new IllegalArgumentException("Выберите готовую машину и дату не раньше сегодняшней");
        vehicle.setServiceDue(due);
        return maintenanceRepo.save(new MaintenanceRecord(vehicle, now, "[План ТО] " + due));
    }

    @Transactional
    public Trip confirmDriverReturn(Long tripId, String method) {
        Trip trip = tripRepo.findById(tripId).orElseThrow(() -> new IllegalArgumentException("Рейс не найден"));
        trip.confirmReturn(method, LocalDateTime.now(Driver.FLEET_ZONE));
        return trip;
    }

    @Transactional
    public MaintenanceRecord recommendWriteOff(Long vehicleId, String reason, String mechanic) {
        Vehicle vehicle = findVehicle(vehicleId);
        LocalDateTime time = LocalDateTime.now(Driver.FLEET_ZONE);
        if (vehicle.getStatus() != VehicleStatus.UNDER_MAINTENANCE || time.isBefore(vehicle.getMaintenanceStartedAt()))
            throw new IllegalStateException("Заключение доступно только после начала ТО");
        MaintenanceRecord record = maintenanceRepo.save(new MaintenanceRecord(vehicle, time,
                "[Рекомендация списать] " + mechanic + " — " + requireDescription(reason)));
        vehicle.setRecommendationId(record.getId());
        return record;
    }

    @Transactional
    public MaintenanceRecord decideWriteOff(Long vehicleId, Long recommendationId, boolean approve, String dispatcher) {
        Vehicle vehicle = findVehicle(vehicleId);
        if (vehicle.getStatus() != VehicleStatus.WRITE_OFF_PENDING
                || !vehicle.getRecommendationId().equals(recommendationId))
            throw new IllegalStateException("Нет действующего заключения механика. Обновите страницу");
        if (approve && plans.existsByVehicleId(vehicleId))
            throw new IllegalStateException("Перед списанием отмените назначения этой машины в графике");
        vehicle.setRecommendationId(null);
        // Rejection preserves the original inspection start and returns the vehicle to maintenance.
        if (approve) vehicle.setStatus(VehicleStatus.WRITTEN_OFF);
        String event = approve ? "[Списание] " : "[Возврат на ТО] ";
        return maintenanceRepo.save(new MaintenanceRecord(vehicle, LocalDateTime.now(Driver.FLEET_ZONE),
                event + dispatcher + " · заключение № " + recommendationId));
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
