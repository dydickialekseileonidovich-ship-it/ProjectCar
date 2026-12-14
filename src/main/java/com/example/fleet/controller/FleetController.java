package com.example.fleet.controller;

import com.example.fleet.model.*;
import com.example.fleet.repository.*;
import com.example.fleet.service.FleetService;
import com.example.fleet.service.ScheduleService;
import com.example.fleet.service.DriverCalendar;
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

    private final DriverCalendar calendar;
    private final ScheduleService schedule;
    private final TripPlanRepository plans;

    public FleetController(DriverCalendar calendar, ScheduleService schedule, TripPlanRepository plans, ShipmentRepository shipments, FleetService fleetService,
                           DriverRepository driverRepo,
                           VehicleRepository vehicleRepo,
                           TripRepository tripRepo,
                           MaintenanceRepository maintenanceRepo) {
        this.calendar = calendar;
        this.schedule = schedule;
        this.plans = plans;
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
        data.put("periods", calendar.list());
        data.put("serviceInterval", fleetService.serviceInterval());
        data.put("shipments", shipments.findAll());
        data.put("drivers", driverRepo.findAll());
        data.put("vehicles", vehicleRepo.findAll());
        data.put("plans", plans.findAll());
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
        if (!Set.of("customer", "origin", "destination", "cargo", "due").containsAll(payload.keySet()))
            throw new IllegalArgumentException("Заявка содержит неподдерживаемые параметры");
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

    private Long shipmentId(Map<String, String> payload) {
        String id = payload.get("shipmentId");
        return id == null || id.isBlank() ? null : Long.valueOf(id);
    }

    private int driving(Map<String, String> payload) {
        try {
            return Integer.parseInt(payload.get("drivingMinutes"));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Укажите время за рулём в минутах");
        }
    }

    @PostMapping("/trips/start")
    public Trip startTrip(@RequestBody Map<String, String> payload) {
        String end = payload.get("expectedEnd");
        return schedule.start(Long.valueOf(payload.get("driverId")), Long.valueOf(payload.get("vehicleId")),
                shipmentId(payload), parseTime(payload.get("startTime")),
                parseTime(end), driving(payload));
    }

    @PostMapping("/plans")
    public TripPlan reserve(@RequestBody Map<String, String> payload) {
        return schedule.reserve(Long.valueOf(payload.get("driverId")), Long.valueOf(payload.get("vehicleId")),
                shipmentId(payload), parseTime(payload.get("startTime")), parseTime(payload.get("expectedEnd")), driving(payload));
    }

    @PostMapping("/plans/{id}/depart")
    public Trip depart(@PathVariable Long id) { return schedule.depart(id); }

    @PostMapping("/plans/{id}/cancel")
    public TripPlan cancelPlan(@PathVariable Long id) { return schedule.cancel(id); }

    @PostMapping("/trips/{id}/return-time")
    public Trip estimate(@PathVariable Long id, @RequestBody Map<String, String> payload) {
        return schedule.setReturn(id, parseTime(payload.get("expectedEnd")));
    }

    /**
     * Завершение активного рейса.
     */
    @PostMapping("/trips/{tripId}/finish")
    @org.springframework.transaction.annotation.Transactional
    public Trip finishTrip(@PathVariable Long tripId, @RequestBody Map<String, String> payload) {
        LocalDateTime endTime = parseTime(payload.get("endTime"));
        Trip trip = fleetService.finishTrip(tripId, endTime);
        String actual = payload.get("drivingMinutes");
        if (actual != null && !actual.isBlank()) {
            int minutes = driving(payload);
            if (minutes < 0 || minutes > java.time.Duration.between(trip.getStartTime(), endTime).toMinutes())
                throw new IllegalArgumentException("Проверьте время вождения и продолжительность рейса");
            trip.setDrivingMinutes(minutes);
        }
        return trip;
    }

    /**
     * Работы в пути и на базе. Полное ТО доступно в будни с 08:00 до 17:00.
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

    public record PeriodInput(String kind, String startTime, String endTime, Integer weeks, Set<Integer> weekdays, String location) {}

    @PostMapping("/drivers/{id}/periods")
    public List<DriverPeriod> addPeriods(@PathVariable Long id, @RequestBody PeriodInput payload) {
        if (payload.kind() == null) throw new IllegalArgumentException("Выберите тип периода");
        return calendar.add(id, DriverPeriod.Kind.valueOf(payload.kind()), parseTime(payload.startTime()),
                parseTime(payload.endTime()), payload.weeks() == null ? 1 : payload.weeks(),
                payload.weekdays() == null ? Set.of() : payload.weekdays(), payload.location());
    }

    @PostMapping("/periods/{id}/cancel")
    public DriverPeriod cancelPeriod(@PathVariable Long id) { return calendar.cancel(id); }

    @PostMapping("/drivers/{driverId}/availability")
    @org.springframework.transaction.annotation.Transactional
    public Driver setDriverAvailability(@PathVariable Long driverId, @RequestBody Map<String, String> payload) {
        String status = payload.getOrDefault("status", "");
        if ("AVAILABLE".equals(status)) {
            return fleetService.setDriverAbsence(driverId, null, null);
        }
        calendar.checkImmediateAbsence(driverId, parseTime(payload.get("until")));
        return fleetService.setDriverAbsence(driverId, DriverAbsence.valueOf(status),
                parseTime(payload.get("until")));
    }

    @PostMapping("/trips/{id}/driver-return")
    public Trip driverReturn(@PathVariable Long id, @RequestBody Map<String, String> payload) {
        return fleetService.confirmDriverReturn(id, payload.get("method"));
    }

    @PostMapping("/trips/{id}/tow")
    public MaintenanceRecord confirmTow(@PathVariable Long id) { return fleetService.confirmTow(id); }

    @PostMapping("/settings/service-interval")
    public ServiceSettings interval(@RequestBody Map<String,String> payload) {
        return fleetService.changeInterval(Integer.parseInt(payload.get("months")));
    }

    @PostMapping("/vehicles/{id}/service-date")
    public MaintenanceRecord planService(@PathVariable Long id, @RequestBody Map<String,String> payload) {
        try {
            return fleetService.planService(id, java.time.LocalDate.parse(payload.getOrDefault("due", "")));
        } catch (java.time.format.DateTimeParseException ex) {
            throw new IllegalArgumentException("Укажите дату ТО");
        }
    }

    @PostMapping("/mechanic/vehicles/{id}/inspection")
    public MaintenanceRecord inspect(@PathVariable Long id, @RequestBody Map<String,String> payload,
                                     java.security.Principal mechanic) {
        String result = payload.get("result");
        if (!"PASS".equals(result) && !"DEFECT".equals(result))
            throw new IllegalArgumentException("Укажите результат осмотра");
        return fleetService.inspect(id, Long.valueOf(payload.get("tripId")), "PASS".equals(result),
                payload.get("note"), mechanic.getName());
    }

    @GetMapping("/mechanic/vehicles")
    public List<Vehicle> inspections() {
        return vehicleRepo.findAll().stream()
                .filter(v -> v.getStatus() == VehicleStatus.UNDER_MAINTENANCE || v.getStatus() == VehicleStatus.WAITING_INSPECTION).toList();
    }

    @PostMapping("/mechanic/vehicles/{vehicleId}/recommend")
    public MaintenanceRecord recommend(@PathVariable Long vehicleId, @RequestBody Map<String, String> payload,
                                       java.security.Principal mechanic) {
        return fleetService.recommendWriteOff(vehicleId, payload.get("reason"), mechanic.getName());
    }

    @PostMapping("/vehicles/{vehicleId}/write-off")
    public MaintenanceRecord decideWriteOff(@PathVariable Long vehicleId, @RequestBody Map<String, String> payload,
                                            java.security.Principal dispatcher) {
        String decision = payload.get("decision");
        if (!"APPROVE".equals(decision) && !"REJECT".equals(decision))
            throw new IllegalArgumentException("Подтвердите списание или верните машину на ТО");
        return fleetService.decideWriteOff(vehicleId, Long.valueOf(payload.get("recommendationId")),
                "APPROVE".equals(decision), dispatcher.getName());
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
        if (!rawCats.equals(List.of("TRUCK")))
            throw new IllegalArgumentException("Для регистрации подтвердите права категории C");
        categories.add(VehicleCategory.TRUCK);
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
        if (!"TRUCK".equals(payload.getOrDefault("category", "TRUCK")))
            throw new IllegalArgumentException("Доступны только грузовые автомобили категории C");
        VehicleCategory category = VehicleCategory.TRUCK;
        Vehicle vehicle = new Vehicle(licensePlate.strip().toUpperCase(Locale.ROOT), model.strip(), category);
        vehicle.setServiceDue(java.time.LocalDate.now(Driver.FLEET_ZONE).plusMonths(fleetService.serviceInterval()));
        return vehicleRepo.save(vehicle);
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
