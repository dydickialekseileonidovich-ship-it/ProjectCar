package com.example.fleet.model;

import jakarta.persistence.Embeddable;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@Embeddable
public class CargoPermit {
    public static final List<String> CLASSES = List.of("1","2","3","4.1","4.2","4.3","5.1","5.2","6.1","6.2","7","8","9");
    public static final List<String> VEHICLE_TYPES = List.of("EX/II","EX/III","FL","AT","MEMU");
    private String adrVehicleType;
    private String approvedClasses;
    private String carriageScope;
    private String documentRef;
    private LocalDate validThrough;

    protected CargoPermit() {}

    public static CargoPermit from(Map<String,String> input) {
        if ("revoke".equals(input.get("operation"))) return null;
        CargoPermit permit = new CargoPermit();
        List<String> classes = Arrays.stream(input.getOrDefault("classes", "").split(",", -1))
                .map(String::strip).distinct().toList();
        if (!CLASSES.containsAll(classes)) throw new IllegalArgumentException("Выберите допустимые классы ДОПОГ");
        permit.adrVehicleType = input.getOrDefault("vehicleType", "");
        if (!permit.adrVehicleType.isEmpty() && !VEHICLE_TYPES.contains(permit.adrVehicleType))
            throw new IllegalArgumentException("Неизвестный тип ТС по ДОПОГ");
        permit.approvedClasses = String.join(",", classes);
        permit.carriageScope = input.getOrDefault("scope", "");
        if (!List.of("PACKAGES","TANK","BOTH").contains(permit.carriageScope))
            throw new IllegalArgumentException("Укажите способ перевозки");
        permit.documentRef = input.getOrDefault("document", "").strip();
        if (permit.documentRef.isEmpty() || permit.documentRef.length() > 200)
            throw new IllegalArgumentException("Укажите документ или основание допуска");
        try {
            permit.validThrough = LocalDate.parse(input.getOrDefault("until", ""));
        } catch (java.time.format.DateTimeParseException ex) {
            throw new IllegalArgumentException("Укажите срок действия допуска");
        }
        return permit;
    }

    public boolean covers(String cargoClass, String mode, LocalDate departure) {
        return !validThrough.isBefore(departure) && getClasses().contains(cargoClass)
                && ("BOTH".equals(carriageScope) || carriageScope.equals(mode));
    }
    public List<String> getClasses() { return List.of(approvedClasses.split(",")); }
    public String getVehicleType() { return adrVehicleType; }
    public String getScope() { return carriageScope; }
    public String getDocument() { return documentRef; }
    public LocalDate getUntil() { return validThrough; }
}
