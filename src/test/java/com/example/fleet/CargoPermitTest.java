package com.example.fleet;

import com.example.fleet.model.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class CargoPermitTest {
    @Test
    void dangerousShipmentRequiresBothValidPermitsAndRequestedVehicleType() {
        var driver = new Driver("Водитель", Set.of(VehicleCategory.TRUCK));
        var truck = new Vehicle("ТЕСТ", "Грузовой", VehicleCategory.TRUCK);
        var date = LocalDateTime.of(2026, 12, 7, 9, 0);
        var trip = new Trip(driver, truck, date);
        var order = new Shipment("Клиент", "Минск", "Брест", "Груз", date.plusDays(1));
        order.classify("3", "1203", "TANK");
        order.requireVehicleType("FL");
        var permit = CargoPermit.from(Map.of("classes","2,3","scope","TANK","until","2026-12-07","document","123"));
        assertTrue(permit.covers("3", "TANK", date.toLocalDate()));
        assertFalse(permit.covers("3", "TANK", date.plusDays(1).toLocalDate()));
        assertFalse(permit.covers("3", "PACKAGES", date.toLocalDate()));
        assertFalse(permit.covers("8", "TANK", date.toLocalDate()));
        assertThrows(IllegalStateException.class, () -> order.dispatch(trip));
        driver.setCargoPermit(permit);
        assertThrows(IllegalStateException.class, () -> order.dispatch(trip));
        truck.setCargoPermit(permit);
        assertThrows(IllegalStateException.class, () -> order.dispatch(trip));
        truck.setCargoPermit(CargoPermit.from(Map.of("classes","3","scope","BOTH","until","2026-12-08","document","456","vehicleType","FL")));
        order.dispatch(trip);
        assertEquals("IN_TRANSIT",order.getStatus());
    }
}
