package com.example.fleet;

import com.example.fleet.model.*;
import com.example.fleet.repository.*;
import com.example.fleet.service.FleetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Интеграционные автотесты JUnit 5 для проверки бизнес-правил автопарка.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:testfleet")
@Transactional
public class FleetServiceTest {

    @Autowired
    private FleetService fleetService;

    @Autowired
    private DriverRepository driverRepo;

    @Autowired
    private VehicleRepository vehicleRepo;

    private Driver driver;
    private Vehicle truck;
    private Vehicle bus;

    @BeforeEach
    void setUp() {
        driver = driverRepo.save(new Driver("Алексей Смирнов", Set.of(VehicleCategory.TRUCK)));
        truck = vehicleRepo.save(new Vehicle("T999TT", "MAN TGX", VehicleCategory.TRUCK));
        bus = vehicleRepo.save(new Vehicle("M555MM", "Mercedes Tourismo", VehicleCategory.BUS));
    }

    @Test
    void testCategoryMismatchThrowsException() {
        assertThrows(IllegalStateException.class, () ->
                fleetService.startTrip(driver.getId(), bus.getId(), LocalDateTime.now())
        );
    }

    @Test
    void testUnservicedVehicleCannotStartNewTrip() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 16, 8, 0);
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        fleetService.finishTrip(trip.getId(), start.plusHours(5));

        assertThrows(IllegalStateException.class, () ->
                fleetService.startTrip(driver.getId(), truck.getId(), start.plusHours(6))
        );
    }

    @Test
    void testMaintenanceOutsideWorkingHoursThrowsException() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 16, 8, 0);
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        fleetService.finishTrip(trip.getId(), start.plusHours(5));
        fleetService.inspect(truck.getId(), trip.getId(), false, "Неисправность", "Механик");

        LocalDateTime eveningTime = LocalDateTime.of(2026, 11, 16, 19, 0);
        assertThrows(IllegalStateException.class, () ->
                fleetService.performMaintenance(truck.getId(), "Мойка", eveningTime)
        );

        LocalDateTime validTime = LocalDateTime.of(2026, 11, 16, 14, 0);
        assertDoesNotThrow(() ->
                fleetService.performMaintenance(truck.getId(), "Мойка", validTime)
        );
    }

    /**
     * Тест 4: Дозаправка автомобиля прямо во время активного рейса (IN_USE) разрешена в любое время
     * и сохраняется в список работ без прерывания рейса.
     */
    @Test
    void testRefuelDuringActiveTripAllowed() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 16, 20, 0);
        fleetService.startTrip(driver.getId(), truck.getId(), start);

        MaintenanceRecord record = assertDoesNotThrow(() ->
                fleetService.performMaintenance(truck.getId(), "Дозаправка 100л на трассе", start.plusHours(2))
        );
        assertTrue(record.getDescription().contains("Дозаправка"));
        assertEquals(VehicleStatus.IN_USE, truck.getStatus());
    }

    /**
     * Тест 5: Занятый водитель не может одновременно начать второй рейс на другом автомобиле.
     */
    @Test
    void testBusyDriverCannotStartSecondTrip() {
        Vehicle secondTruck = vehicleRepo.save(new Vehicle("T888TT", "Scania R500", VehicleCategory.TRUCK));
        LocalDateTime start = LocalDateTime.of(2026, 11, 16, 9, 0);
        fleetService.startTrip(driver.getId(), truck.getId(), start);

        assertThrows(IllegalStateException.class, () ->
                fleetService.startTrip(driver.getId(), secondTruck.getId(), start.plusHours(1))
        );
    }

    /**
     * Тест 6: Послерейсовое ТО на базе запрещено в выходные дни (суббота/воскресенье).
     */
    @Test
    void testMaintenanceOnWeekendThrowsException() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 21, 8, 0); // Суббота
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        fleetService.finishTrip(trip.getId(), start.plusHours(3));
        fleetService.inspect(truck.getId(), trip.getId(), false, "Неисправность", "Механик");

        LocalDateTime saturdayNoon = LocalDateTime.of(2026, 11, 21, 12, 0);
        assertThrows(IllegalStateException.class, () ->
                fleetService.performMaintenance(truck.getId(), "Мойка", saturdayNoon)
        );
    }

    /**
     * Тест 7: Проверка корректности формирования аналитических отчетов по часам и поездкам.
     */
    @Test
    void testReportsCalculation() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 16, 8, 0);
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        fleetService.finishTrip(trip.getId(), start.plusHours(7));

        assertEquals(7L, fleetService.getDriverWorkHoursReport().get("Алексей Смирнов"));
        assertEquals(1L, fleetService.getVehicleUsageReport().get("MAN TGX (T999TT)"));
    }

    @Test
    void vacationAndRestBlockDispatchUntilCleared() {
        LocalDateTime now = LocalDateTime.now(Driver.FLEET_ZONE);
        for (DriverAbsence absence : DriverAbsence.values()) {
            fleetService.setDriverAbsence(driver.getId(), absence, now.plusDays(1));
            assertEquals(absence, driver.getCurrentAbsence());
            assertThrows(IllegalStateException.class, () ->
                    fleetService.startTrip(driver.getId(), truck.getId(), now));
        }
        fleetService.setDriverAbsence(driver.getId(), null, null);
        assertNull(driver.getCurrentAbsence());
        assertDoesNotThrow(() -> fleetService.startTrip(driver.getId(), truck.getId(), now));
    }

    @Test
    void emergencyRepairCanContinueOrInterruptTheTrip() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 21, 22, 0);
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        assertThrows(IllegalStateException.class, () ->
                fleetService.setDriverAbsence(driver.getId(), DriverAbsence.REST,
                        LocalDateTime.now(Driver.FLEET_ZONE).plusHours(8)));
        fleetService.performMaintenance(truck.getId(), "Замена колеса", start.plusMinutes(10),
                MaintenanceAction.ROADSIDE_REPAIR);
        assertNull(trip.getEndTime());
        fleetService.performMaintenance(truck.getId(), "Двигатель заглох", start.plusMinutes(20),
                MaintenanceAction.BREAKDOWN);
        assertEquals(start.plusMinutes(20), trip.getEndTime());
        assertEquals("Двигатель заглох", trip.getEndReason());
        assertFalse(driver.isBusy());
        assertEquals(VehicleStatus.AWAITING_TOW, truck.getStatus());
        assertThrows(IllegalStateException.class, () -> fleetService.finishTrip(trip.getId(), start.plusHours(1)));
    }

    @Test
    void driverReturnsAfterBreakdown() {
        var trip = fleetService.startTrip(driver.getId(), truck.getId(), minute().minusHours(2));
        fleetService.performMaintenance(truck.getId(), "Поломка", minute().minusHours(1), MaintenanceAction.BREAKDOWN);
        assertEquals(trip.getId(), driver.getReturnTripId());
        var other = vehicleRepo.save(new Vehicle("AB1234", "MAN", VehicleCategory.TRUCK));
        assertThrows(IllegalStateException.class, () -> fleetService.startTrip(driver.getId(), other.getId(), minute()));
        fleetService.confirmDriverReturn(trip.getId(), "С коллегой");
        assertNull(driver.getReturnTripId());
        assertEquals("С коллегой", trip.getReturnMethod());
        assertNotNull(trip.getDriverReturnedAt());
        assertEquals(VehicleStatus.AWAITING_TOW, truck.getStatus());
        fleetService.confirmTow(trip.getId());
        assertEquals(VehicleStatus.NEEDS_MAINTENANCE, truck.getStatus());
    }

    @Test
    void routineInspectionReleasesTruckUnlessServiceDue() {
        var due = minute().toLocalDate().plusDays(2);
        fleetService.planService(truck.getId(), due);
        var trip = fleetService.startTrip(driver.getId(), truck.getId(), minute().minusHours(2));
        fleetService.finishTrip(trip.getId(), minute().minusHours(1));
        assertEquals(VehicleStatus.WAITING_INSPECTION, truck.getStatus());
        fleetService.inspect(truck.getId(), trip.getId(), true, "", "Механик");
        assertEquals(VehicleStatus.AVAILABLE, truck.getStatus());
        assertEquals(due, truck.getServiceDue());
        fleetService.planService(truck.getId(), minute().toLocalDate());
        assertEquals(VehicleStatus.NEEDS_MAINTENANCE, truck.getStatus());
    }

    @Test
    void unscheduledFullMaintenanceRestartsIntervalFromCompletion() {
        assertEquals(6, fleetService.serviceInterval());
        var start = LocalDateTime.of(2026, 12, 14, 8, 0);
        truck.setServiceDue(start.toLocalDate().plusDays(3));
        fleetService.performMaintenance(truck.getId(), "Ремонт", start, MaintenanceAction.REQUEST_INSPECTION);
        fleetService.performMaintenance(truck.getId(), "Начало", start, MaintenanceAction.BASE_SERVICE);
        var end = start.plusDays(1);
        fleetService.performMaintenance(truck.getId(), "Готово", end, MaintenanceAction.CONFIRM_SERVICE);
        assertEquals(end.toLocalDate().plusMonths(6), truck.getServiceDue());
        fleetService.changeInterval(4);
        assertEquals(4, fleetService.serviceInterval());
        assertEquals(end.toLocalDate().plusMonths(6), truck.getServiceDue());
    }

    @Test
    void cannotWriteOffDuringTrip() {
        var trip = fleetService.startTrip(driver.getId(), truck.getId(), minute().minusHours(1));
        assertThrows(IllegalStateException.class, () ->
                fleetService.decideWriteOff(truck.getId(), 1L, true, "Диспетчер"));
        assertTrue(driver.isBusy());
        assertNull(trip.getEndTime());
    }

    private MaintenanceRecord inspection() {
        var time = LocalDateTime.of(2025, 1, 13, 9, 0);
        fleetService.performMaintenance(truck.getId(), "Осмотр", time, MaintenanceAction.REQUEST_INSPECTION);
        fleetService.performMaintenance(truck.getId(), "Проверка", time, MaintenanceAction.BASE_SERVICE);
        return fleetService.recommendWriteOff(truck.getId(), "Износ", "Механик");
    }

    @Test
    void reviewAndFinalDecision() {
        var record = inspection();
        assertEquals(VehicleStatus.WRITE_OFF_PENDING, truck.getStatus());
        assertEquals(record.getId(), truck.getRecommendationId());
        var decision = fleetService.decideWriteOff(truck.getId(), record.getId(), true, "Диспетчер");
        assertTrue(decision.getDescription().contains("Диспетчер"));
        assertEquals(VehicleStatus.WRITTEN_OFF, truck.getStatus());
        assertNull(truck.getRecommendationId());
    }

    @Test
    void rejectionResumesMaintenanceAndOldDecisionCannotBeReused() {
        var record = inspection();
        fleetService.decideWriteOff(truck.getId(), record.getId(), false, "Диспетчер");
        assertEquals(VehicleStatus.UNDER_MAINTENANCE, truck.getStatus());
        fleetService.recommendWriteOff(truck.getId(), "Повторный осмотр", "Механик");
        assertThrows(IllegalStateException.class, () ->
                fleetService.decideWriteOff(truck.getId(), record.getId(), true, "Диспетчер"));
    }

    @Test
    void pendingVehicleCannotBeBooked() {
        inspection();
        assertThrows(IllegalStateException.class, () -> schedule.reserve(driver.getId(), truck.getId(), null,
                minute().plusHours(1), minute().plusHours(3)));
    }

    @Test
    void resolveExistingPlansBeforeWriteOff() {
        schedule.reserve(driver.getId(), truck.getId(), null, minute().plusHours(1), minute().plusHours(3));
        var record = inspection();
        assertThrows(IllegalStateException.class, () ->
                fleetService.decideWriteOff(truck.getId(), record.getId(), true, "Диспетчер"));
    }

    @Test
    void serviceRequiresExplicitConfirmationBeforeDispatch() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 16, 8, 0);
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        fleetService.finishTrip(trip.getId(), start.plusHours(1));
        fleetService.inspect(truck.getId(), trip.getId(), false, "Неисправность", "Механик");
        fleetService.performMaintenance(truck.getId(), "Осмотр", start.plusHours(2));
        assertEquals(VehicleStatus.UNDER_MAINTENANCE, truck.getStatus());
        assertThrows(IllegalStateException.class, () -> fleetService.startTrip(driver.getId(), truck.getId(), start.plusHours(3)));
        assertThrows(IllegalArgumentException.class, () -> fleetService.performMaintenance(truck.getId(),
                "Готово", start.plusHours(1), MaintenanceAction.CONFIRM_SERVICE));
        fleetService.performMaintenance(truck.getId(), "Осмотр завершён", start.plusHours(3), MaintenanceAction.CONFIRM_SERVICE);
        assertEquals(VehicleStatus.AVAILABLE, truck.getStatus());
        assertThrows(IllegalStateException.class, () -> fleetService.performMaintenance(truck.getId(),
                "Повтор", start.plusHours(4), MaintenanceAction.CONFIRM_SERVICE));
    }

    @Autowired private com.example.fleet.service.ScheduleService schedule;
    @Autowired private ShipmentRepository shipments;
    @Autowired private TripPlanRepository plans;

    private LocalDateTime minute() {
        return LocalDateTime.now(Driver.FLEET_ZONE).withSecond(0).withNano(0);
    }

    @Test
    void busyDriverCanReserveAfterReturnAndCancelWithoutEndingTrip() {
        var now = minute();
        var order = shipments.save(new Shipment("Компания", "Минск", "Брест", "Товар", now.plusDays(2)));
        var trip = schedule.start(driver.getId(), truck.getId(), null, now, null);
        schedule.setReturn(trip.getId(), now.plusHours(3));
        var plan = schedule.reserve(driver.getId(), truck.getId(), order.getId(), now.plusHours(3), now.plusHours(6));
        assertEquals("PLANNED", order.getStatus());
        assertTrue(driver.isBusy());
        assertEquals(VehicleStatus.IN_USE, truck.getStatus());
        schedule.cancel(plan.getId());
        assertEquals("OPEN", order.getStatus());
        assertNull(trip.getEndTime());
        assertTrue(plans.findById(plan.getId()).isEmpty());
    }

    @Test
    void rejectOverlappingActiveDriverEvenWithAnotherVehicle() {
        var now = minute();
        var other = vehicleRepo.save(new Vehicle("AA1111", "DAF", VehicleCategory.TRUCK));
        schedule.start(driver.getId(), truck.getId(), null, now, now.plusHours(2));
        assertThrows(IllegalStateException.class, () -> schedule.reserve(driver.getId(), other.getId(),
                null, now.plusHours(1), now.plusHours(3)));
    }

    @Test
    void rejectOverlappingVehicleEvenWithAnotherDriver() {
        var now = minute();
        var other = driverRepo.save(new Driver("Второй", Set.of(VehicleCategory.TRUCK)));
        schedule.reserve(driver.getId(), truck.getId(), null, now.plusHours(2), now.plusHours(5));
        assertFalse(driver.isBusy());
        assertEquals(VehicleStatus.AVAILABLE, truck.getStatus());
        assertThrows(IllegalStateException.class, () -> schedule.reserve(other.getId(), truck.getId(),
                null, now.plusHours(1), now.plusHours(3)));
    }

    @Test
    void dispatchConvertsPlanToActualTrip() {
        var now = minute();
        var order = shipments.save(new Shipment("Компания", "Минск", "Брест", "Товар", now.plusDays(2)));
        var plan = plans.save(new TripPlan(driver, truck, now.minusHours(1), now.plusHours(4)));
        order.reserve(plan);
        var actual = schedule.depart(plan.getId());
        assertEquals("IN_TRANSIT", order.getStatus());
        assertEquals(actual.getId(), order.getTripId());
        assertNull(order.getPlanId());
        assertEquals(plan.getExpectedEnd(), actual.getExpectedEnd());
        assertTrue(driver.isBusy());
        assertTrue(plans.findById(plan.getId()).isEmpty());
    }

    @Test
    void delayedDriverCannotActuallyDepartTwice() {
        var now = minute();
        fleetService.startTrip(driver.getId(), truck.getId(), now.minusHours(2));
        var plan = plans.save(new TripPlan(driver, truck, now.minusHours(1), now.plusHours(4)));
        assertThrows(IllegalStateException.class, () -> schedule.depart(plan.getId()));
    }
}
