package com.example.fleet;

import com.example.fleet.model.*;
import com.example.fleet.repository.*;
import com.example.fleet.service.FleetService;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * Главный класс запуска Spring Boot приложения.
 */
@SpringBootApplication
public class FleetApplication {

    public static void main(String[] args) {
        SpringApplication.run(FleetApplication.class, args);
    }

    /**
     * Демонстрационный сценарий (выполняется автоматически сразу после старта приложения).
     * Показывает полный жизненный цикл работы автопарка и выводит отчеты в консоль.
     */
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "fleet.demo", havingValue = "true")
    @Bean
    public CommandLineRunner demo(DriverRepository driverRepo,
                                  VehicleRepository vehicleRepo,
                                  ShipmentRepository shipments,
                                  org.springframework.transaction.support.TransactionTemplate transactions,
                                  FleetService fleetService) {
        return args -> transactions.executeWithoutResult(transaction -> {
            if (driverRepo.count() > 0 || vehicleRepo.count() > 0 || shipments.count() > 0) return;
            LocalDateTime now = LocalDateTime.now(Driver.FLEET_ZONE).withSecond(0).withNano(0);
            Driver driver = driverRepo.save(new Driver("Андрей Ковалёв", Set.of(VehicleCategory.TRUCK)));
            Driver relief = driverRepo.save(new Driver("Ольга Миронова", Set.of(VehicleCategory.TRUCK)));
            driverRepo.save(new Driver("Сергей Новик", Set.of(VehicleCategory.TRUCK)));
            Vehicle truck = vehicleRepo.save(new Vehicle("АВ 4821-7", "МАЗ 5340", VehicleCategory.TRUCK));
            Vehicle van = vehicleRepo.save(new Vehicle("АМ 7310-7", "MAN TGL", VehicleCategory.TRUCK));
            vehicleRepo.save(new Vehicle("АС 2064-7", "Volvo FL", VehicleCategory.TRUCK));

            for (Vehicle vehicle : vehicleRepo.findAll()) {
                vehicle.setServiceDue(now.toLocalDate().plusMonths(fleetService.serviceInterval()));
            }
            Trip previous = fleetService.startTrip(relief.getId(), van.getId(), now.minusHours(6));
            fleetService.finishTrip(previous.getId(), now.minusHours(2));
            fleetService.setDriverAbsence(relief.getId(), DriverAbsence.REST, now.plusHours(6));
            Trip active = fleetService.startTrip(driver.getId(), truck.getId(), now.minusHours(1));
            Shipment shipment = new Shipment("Склад Восточный", "Минск", "Брест", "Паллеты с упаковкой", now.plusHours(4));
            shipment.dispatch(active);
            shipments.save(shipment);
            shipments.save(new Shipment("Торговый дом Запад", "Минск", "Гродно", "Стеллажи", now.plusHours(8)));
        });
    }
}
