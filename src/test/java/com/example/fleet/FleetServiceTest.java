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
        assertEquals(VehicleStatus.NEEDS_MAINTENANCE, truck.getStatus());
        assertThrows(IllegalStateException.class, () -> fleetService.finishTrip(trip.getId(), start.plusHours(1)));
    }

    @Test
    void writingOffActiveVehicleKeepsHistoryAndBlocksReuse() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 21, 22, 0);
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        MaintenanceRecord record = fleetService.writeOffVehicle(truck.getId(), "Утрата после аварии", start.plusHours(1));

        assertTrue(record.getDescription().contains("Утрата после аварии"));
        assertEquals(start.plusHours(1), trip.getEndTime());
        assertFalse(driver.isBusy());
        assertEquals(VehicleStatus.WRITTEN_OFF, truck.getStatus());
        assertThrows(IllegalStateException.class, () ->
                fleetService.startTrip(driver.getId(), truck.getId(), start.plusHours(2)));
        assertThrows(IllegalStateException.class, () ->
                fleetService.performMaintenance(truck.getId(), "Осмотр", start.plusHours(2)));
        assertThrows(IllegalStateException.class, () ->
                fleetService.writeOffVehicle(truck.getId(), "Повтор", start.plusHours(2)));
    }
    @Test
    void serviceRequiresExplicitConfirmationBeforeDispatch() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 16, 8, 0);
        Trip trip = fleetService.startTrip(driver.getId(), truck.getId(), start);
        fleetService.finishTrip(trip.getId(), start.plusHours(1));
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
