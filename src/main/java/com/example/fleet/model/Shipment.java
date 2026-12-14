package com.example.fleet.model;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
public class Shipment {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Version
    private long version;
    private String customer;
    private String origin;
    private String destination;
    private String cargo;
    private LocalDateTime due;
    private String requiredVehicleType;
    private String cargoClass;
    private String unNumber;
    private String carriageMode;
    private boolean cancelled;
    private boolean delivered;
    @OneToOne
    @JoinColumn(unique = true)
    private Trip trip;
    @OneToOne
    private TripPlan plan;

    public Long getPlanId() { return plan == null ? null : plan.getId(); }
    public void reserve(TripPlan plan) {
        requireOpen();
        checkPermit(plan.getDriver(), plan.getVehicle(), plan.getStartTime());
        this.plan = plan;
    }
    public void releasePlan() { plan = null; }

    protected Shipment() {}

    public Shipment(String customer, String origin, String destination, String cargo, LocalDateTime due) {
        this.customer = required(customer);
        this.origin = required(origin);
        this.destination = required(destination);
        this.cargo = required(cargo);
        if (this.origin.equalsIgnoreCase(this.destination)) throw new IllegalArgumentException("Укажите разные пункты маршрута");
        this.due = due;
    }

    private String required(String value) {
        if (value == null || value.isBlank() || value.strip().length() > 255)
            throw new IllegalArgumentException("Заполните все поля заявки (до 255 символов)");
        return value.strip();
    }

    public void requireOpen() {
        if (trip != null || plan != null || cancelled) throw new IllegalStateException("Заявка уже обработана");
    }

    public void classify(String cargoClass, String unNumber, String mode) {
        if (cargoClass == null || cargoClass.isBlank()) {
            if ((unNumber != null && !unNumber.isBlank()) || (mode != null && !mode.isBlank()))
                throw new IllegalArgumentException("Укажите класс опасного груза");
            return;
        }
        if (!CargoPermit.CLASSES.contains(cargoClass) || unNumber == null || !unNumber.matches("[0-9]{4}")
                || !("PACKAGES".equals(mode) || "TANK".equals(mode)))
            throw new IllegalArgumentException("Проверьте класс, четырёхзначный номер ООН и способ перевозки");
        this.cargoClass = cargoClass;
        this.unNumber = unNumber;
        carriageMode = mode;
    }

    public void requireVehicleType(String type) {
        if (type == null || type.isBlank()) return;
        if (cargoClass == null || !CargoPermit.VEHICLE_TYPES.contains(type))
            throw new IllegalArgumentException("Проверьте требуемый тип ТС по ДОПОГ");
        requiredVehicleType = type;
    }

    public String getRequiredVehicleType() { return requiredVehicleType; }
    public String getCargoClass() { return cargoClass; }
    public String getUnNumber() { return unNumber; }
    public String getCarriageMode() { return carriageMode; }

    public void dispatch(Trip trip) {
        requireOpen();
        checkPermit(trip.getDriver(), trip.getVehicle(), trip.getStartTime());
        this.trip = trip;
    }

    private void checkPermit(Driver assignedDriver, Vehicle assignedVehicle, LocalDateTime start) {
        if (cargoClass != null) {
            var date = start.toLocalDate();
            CargoPermit driver = assignedDriver.getCargoPermit();
            CargoPermit vehicle = assignedVehicle.getCargoPermit();
            if (driver == null || !driver.covers(cargoClass, carriageMode, date))
                throw new IllegalStateException("Нет действующего допуска водителя для этого груза и способа перевозки");
            if (vehicle == null || !vehicle.covers(cargoClass, carriageMode, date)
                    || (requiredVehicleType != null && !requiredVehicleType.equals(vehicle.getVehicleType())))
                throw new IllegalStateException("Нет действующего допуска автомобиля для этого груза и способа перевозки");
        }
    }

    public void cancel() {
        requireOpen();
        cancelled = true;
    }

    public void confirmDelivery() {
        if (!"AWAITING_CONFIRMATION".equals(getStatus())) {
            throw new IllegalStateException("Доставку можно подтвердить после штатного завершения рейса");
        }
        delivered = true;
    }

    public String getStatus() {
        if (delivered) return "DELIVERED";
        if (cancelled) return "CANCELLED";
        if (plan != null) return "PLANNED";
        if (trip == null) return "OPEN";
        if (trip.getEndTime() == null) return "IN_TRANSIT";
        return trip.getEndReason() == null ? "AWAITING_CONFIRMATION" : "INTERRUPTED";
    }

    public Long getId() { return id; }
    public Long getTripId() { return trip == null ? null : trip.getId(); }
    public String getCustomer() { return customer; }
    public String getOrigin() { return origin; }
    public String getDestination() { return destination; }
    public String getCargo() { return cargo; }
    public LocalDateTime getDue() { return due; }
}
