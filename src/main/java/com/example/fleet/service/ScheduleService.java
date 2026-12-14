package com.example.fleet.service;

import com.example.fleet.model.*;
import com.example.fleet.repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Service
@Transactional
public class ScheduleService {
    private final EntityManager em;
    private final TripPlanRepository plans;
    private final TripRepository trips;
    private final ShipmentRepository shipments;
    private final FleetService fleet;

    public ScheduleService(EntityManager em, TripPlanRepository plans, TripRepository trips,
                           ShipmentRepository shipments, FleetService fleet) {
        this.em = em;
        this.plans = plans;
        this.trips = trips;
        this.shipments = shipments;
        this.fleet = fleet;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(Driver.FLEET_ZONE).truncatedTo(ChronoUnit.MINUTES);
    }

    // Serialize competing assignments even when there are no existing reservations.
    private <T> T lock(Class<T> type, Long id) {
        T item = em.find(type, id, LockModeType.PESSIMISTIC_WRITE);
        if (item == null) throw new IllegalArgumentException("Запись не найдена. Обновите график");
        return item;
    }

    private void checkWindow(Long driver, Long vehicle, LocalDateTime start, LocalDateTime end) {
        if (end != null && !end.isAfter(start))
            throw new IllegalArgumentException("Возврат должен быть позже выезда");
        for (TripPlan plan : plans.findByDriverIdOrVehicleId(driver, vehicle)) {
            if (start.isBefore(plan.getExpectedEnd())
                    && (end == null || end.isAfter(plan.getStartTime())))
                throw new IllegalStateException("У водителя или машины уже есть рейс. Проверьте время возврата в графике");
        }
    }

    private void checkActive(Trip trip, LocalDateTime start) {
        if (trip.getExpectedEnd() == null || trip.getExpectedEnd().isAfter(start))
            throw new IllegalStateException("Уточните время возврата текущего рейса в графике");
    }

    public TripPlan reserve(Long driverId, Long vehicleId, Long shipmentId, LocalDateTime start, LocalDateTime end) {
        if (!start.isAfter(now()) || end == null)
            throw new IllegalArgumentException("Укажите будущий выезд и плановый возврат");
        Driver driver = lock(Driver.class, driverId);
        Vehicle vehicle = lock(Vehicle.class, vehicleId);
        checkWindow(driverId, vehicleId, start, end);
        trips.findByDriverIdAndEndTimeIsNull(driverId).ifPresent(t -> checkActive(t, start));
        trips.findByVehicleIdAndEndTimeIsNull(vehicleId).ifPresent(t -> checkActive(t, start));
        if (driver.getCurrentAbsence() != null && start.isBefore(driver.getUnavailableUntil()))
            throw new IllegalStateException("Водитель будет отсутствовать");
        if (vehicle.getCategory() != VehicleCategory.TRUCK || !driver.getCategories().contains(vehicle.getCategory()) || vehicle.getStatus() == VehicleStatus.WRITTEN_OFF
                || vehicle.getStatus() == VehicleStatus.AWAITING_TOW || vehicle.getStatus() == VehicleStatus.WRITE_OFF_PENDING)
            throw new IllegalStateException("Проверьте категорию водителя и статус машины");
        TripPlan plan = plans.save(new TripPlan(driver, vehicle, start, end));
        if (shipmentId != null) lock(Shipment.class, shipmentId).reserve(plan);
        return plan;
    }

    public Trip start(Long driver, Long vehicle, Long shipment, LocalDateTime start, LocalDateTime end) {
        if (start.isAfter(now())) throw new IllegalArgumentException("Для будущего выезда запланируйте рейс");
        lock(Driver.class, driver);
        lock(Vehicle.class, vehicle);
        checkWindow(driver, vehicle, start, end);
        if (end != null && !end.isAfter(now())) throw new IllegalArgumentException("Укажите будущий возврат");
        Trip trip = fleet.startTrip(driver, vehicle, start);
        trip.setExpectedEnd(end);
        if (shipment != null) lock(Shipment.class, shipment).dispatch(trip);
        return trip;
    }

    public TripPlan cancel(Long id) {
        TripPlan plan = lock(TripPlan.class, id);
        shipments.findByPlan_Id(id).ifPresent(Shipment::releasePlan);
        plans.delete(plan);
        return plan;
    }

    public Trip depart(Long id) {
        TripPlan plan = lock(TripPlan.class, id);
        LocalDateTime time = now();
        if (time.isBefore(plan.getStartTime())) throw new IllegalStateException("Время выезда ещё не наступило");
        if (!time.isBefore(plan.getExpectedEnd())) throw new IllegalStateException("Время рейса истекло. Отмените план и назначьте новый");
        Long driver = plan.getDriver().getId();
        Long vehicle = plan.getVehicle().getId();
        lock(Driver.class, driver);
        lock(Vehicle.class, vehicle);
        Trip trip = fleet.startTrip(driver, vehicle, time);
        trip.setExpectedEnd(plan.getExpectedEnd());
        shipments.findByPlan_Id(id).ifPresent(order -> {
            order.releasePlan();
            order.dispatch(trip);
        });
        plans.delete(plan);
        return trip;
    }

    public Trip setReturn(Long id, LocalDateTime end) {
        Trip trip = lock(Trip.class, id);
        if (trip.getEndTime() != null || !end.isAfter(now()))
            throw new IllegalArgumentException("Укажите будущий возврат активного рейса");
        Long driver = trip.getDriver().getId();
        Long vehicle = trip.getVehicle().getId();
        lock(Driver.class, driver);
        lock(Vehicle.class, vehicle);
        checkWindow(driver, vehicle, trip.getStartTime(), end);
        trip.setExpectedEnd(end);
        return trip;
    }
}
