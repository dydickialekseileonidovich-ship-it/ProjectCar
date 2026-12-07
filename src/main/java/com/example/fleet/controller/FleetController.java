package com.example.fleet.controller;

import com.example.fleet.model.*;
import com.example.fleet.repository.*;
import com.example.fleet.service.FleetService;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;

/**
 * REST-контроллер для веб-интерфейса управления автопарком (http://localhost:8080).
 * Обрабатывает HTTP-запросы из браузера и вызывает методы бизнес-логики FleetService.
 */
@RestController
@RequestMapping("/api")
public class FleetController {

    private final ShipmentRepository shipments;
    private final FleetService fleetService;
    private final DriverRepository driverRepo;
    private final VehicleRepository vehicleRepo;
    private final TripRepository tripRepo;
    private final MaintenanceRepository maintenanceRepo;

    public FleetController(ShipmentRepository shipments, FleetService fleetService,
                           DriverRepository driverRepo,
                           VehicleRepository vehicleRepo,
                           TripRepository tripRepo,
                           MaintenanceRepository maintenanceRepo) {
        this.shipments = shipments;
        this.fleetService = fleetService;
        this.driverRepo = driverRepo;
        this.vehicleRepo = vehicleRepo;
        this.tripRepo = tripRepo;
        this.maintenanceRepo = maintenanceRepo;
    }

    /**
     * Получение всех данных автопарка и отчетов одним запросом для отображения на главной панели.
     */
    @GetMapping("/dashboard")
    public Map<String, Object> getDashboard() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("shipments", shipments.findAll());
        data.put("drivers", driverRepo.findAll());
        data.put("vehicles", vehicleRepo.findAll());
        data.put("trips", tripRepo.findAll());
        data.put("maintenances", maintenanceRepo.findAll());
        data.put("driverHoursReport", fleetService.getDriverWorkHoursReport());
        data.put("vehicleUsageReport", fleetService.getVehicleUsageReport());
        return data;
    }

    /**
     * Выезд автомобиля в рейс.
     */
    @PostMapping("/shipments")
    public Shipment createShipment(@RequestBody Map<String,String> payload) {
        Shipment order = new Shipment(payload.get("customer"), payload.get("origin"),
                payload.get("destination"), payload.get("cargo"), parseTime(payload.get("due")));
        order.classify(payload.get("cargoClass"), payload.get("unNumber"), payload.get("carriageMode"));
        order.requireVehicleType(payload.get("requiredVehicleType"));
        return shipments.save(order);
    }

    @PostMapping("/shipments/{id}/cancel")
    @org.springframework.transaction.annotation.Transactional
    public Shipment cancelShipment(@PathVariable Long id) {
        Shipment shipment = shipment(id);
        shipment.cancel();
        return shipment;
    }

    @PostMapping("/shipments/{id}/delivery")
    @org.springframework.transaction.annotation.Transactional
    public Shipment confirmDelivery(@PathVariable Long id) {
        Shipment shipment = shipment(id);
        shipment.confirmDelivery();
        return shipment;
    }

    private Shipment shipment(Long id) {
        return shipments.findById(id).orElseThrow(() -> new IllegalArgumentException("Заявка не найдена"));
    }

    @PostMapping("/trips/start")
    @org.springframework.transaction.annotation.Transactional
    public Trip startTrip(@RequestBody Map<String, String> payload) {
        Long driverId = Long.valueOf(payload.getOrDefault("driverId", ""));
        Long vehicleId = Long.valueOf(payload.getOrDefault("vehicleId", ""));
        LocalDateTime startTime = parseTime(payload.get("startTime"));
        String reference = payload.get("shipmentId");
        Shipment shipment = reference == null || reference.isBlank() ? null : shipment(Long.valueOf(reference));
        Trip trip = fleetService.startTrip(driverId, vehicleId, startTime);
        if (shipment != null) shipment.dispatch(trip);
        return trip;
    }

    /**
     * Завершение активного рейса.
     */
    @PostMapping("/trips/{tripId}/finish")
    public Trip finishTrip(@PathVariable Long tripId, @RequestBody Map<String, String> payload) {
        LocalDateTime endTime = parseTime(payload.get("endTime"));
        return fleetService.finishTrip(tripId, endTime);
    }

    /**
     * Проведение обязательного ТО после рейса (только ПН–ПТ с 08:00 до 17:00).
     */
    @PostMapping("/maintenance")
    public MaintenanceRecord performMaintenance(@RequestBody Map<String, String> payload) {
        Long vehicleId = Long.valueOf(payload.getOrDefault("vehicleId", ""));
        String description = payload.getOrDefault("description", "Плановый осмотр, мойка и заправка");
        LocalDateTime time = parseTime(payload.get("time"));
        String action = payload.get("action");
        return fleetService.performMaintenance(vehicleId, description, time,
                action == null ? null : MaintenanceAction.valueOf(action));
    }

    @PostMapping("/drivers/{id}/cargo-permit")
    @org.springframework.transaction.annotation.Transactional
    public Driver driverPermit(@PathVariable Long id, @RequestBody Map<String,String> payload) {
        Driver driver = driverRepo.findById(id).orElseThrow(() -> new IllegalArgumentException("Водитель не найден"));
        driver.setCargoPermit(CargoPermit.from(payload));
        return driver;
    }

    @PostMapping("/vehicles/{id}/cargo-permit")
    @org.springframework.transaction.annotation.Transactional
    public Vehicle vehiclePermit(@PathVariable Long id, @RequestBody Map<String,String> payload) {
        Vehicle vehicle = vehicleRepo.findById(id).orElseThrow(() -> new IllegalArgumentException("Автомобиль не найден"));
        vehicle.setCargoPermit(CargoPermit.from(payload));
        return vehicle;
    }

    @PostMapping("/drivers/{driverId}/availability")
    public Driver setDriverAvailability(@PathVariable Long driverId, @RequestBody Map<String, String> payload) {
        String status = payload.getOrDefault("status", "");
        if ("AVAILABLE".equals(status)) {
            return fleetService.setDriverAbsence(driverId, null, null);
        }
        return fleetService.setDriverAbsence(driverId, DriverAbsence.valueOf(status),
                parseTime(payload.get("until")));
    }

    @PostMapping("/vehicles/{vehicleId}/write-off")
    public MaintenanceRecord writeOffVehicle(@PathVariable Long vehicleId, @RequestBody Map<String, String> payload) {
        return fleetService.writeOffVehicle(vehicleId, payload.get("reason"), parseTime(payload.get("time")));
    }

    private LocalDateTime parseTime(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Укажите дату и время");
        }
        try {
            return LocalDateTime.parse(value);
        } catch (java.time.format.DateTimeParseException ex) {
            throw new IllegalArgumentException("Некорректная дата или время");
        }
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<Map<String, String>> handleConcurrentChange() {
        return ResponseEntity.status(409).body(Map.of("error", "Данные уже изменились. Обновите панель и повторите действие"));
    }

    /**
     * Добавление нового водителя.
     */
    @PostMapping("/drivers")
    public Driver addDriver(@RequestBody Map<String, Object> payload) {
        String fullName = (String) payload.get("fullName");
        @SuppressWarnings("unchecked")
        List<String> rawCats = (List<String>) payload.get("categories");
        Set<VehicleCategory> categories = new HashSet<>();
        if (fullName == null || fullName.isBlank() || fullName.strip().length() > 255 || rawCats == null || rawCats.isEmpty())
            throw new IllegalArgumentException("Укажите ФИО и категории прав");
        for (String c : rawCats) {
            categories.add(VehicleCategory.valueOf(c));
        }
        return driverRepo.save(new Driver(fullName.strip(), categories));
    }

    /**
     * Добавление нового автомобиля в автопарк.
     */
    @PostMapping("/vehicles")
    public Vehicle addVehicle(@RequestBody Map<String, String> payload) {
        String licensePlate = payload.get("licensePlate");
        String model = payload.get("model");
        if (licensePlate == null || licensePlate.isBlank() || licensePlate.length() > 255 ||
                model == null || model.isBlank() || model.length() > 255)
            throw new IllegalArgumentException("Укажите госномер и модель автомобиля");
        VehicleCategory category = VehicleCategory.valueOf(payload.getOrDefault("category", ""));
        return vehicleRepo.save(new Vehicle(licensePlate.strip().toUpperCase(Locale.ROOT), model.strip(), category));
    }

    /**
     * Перехват бизнес-ошибок (например, нет нужной категории прав или ТО в нерабочее время)
     * и возврат понятного текста ошибки в веб-интерфейс.
     */
    @ExceptionHandler({IllegalStateException.class, IllegalArgumentException.class})
    public ResponseEntity<Map<String, String>> handleBusinessException(RuntimeException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }
}
