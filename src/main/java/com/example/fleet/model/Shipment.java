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
    // Retain a read-only marker so legacy restricted orders cannot be dispatched as ordinary freight.
    @Column(name = "cargo_class", insertable = false, updatable = false)
    private String legacyClassification;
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
        requireSupportedCargo();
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

    public void dispatch(Trip trip) {
        requireOpen();
        requireSupportedCargo();
        this.trip = trip;
    }

    private void requireSupportedCargo() {
        if (legacyClassification != null && !legacyClassification.isBlank())
            throw new IllegalStateException("Архивная заявка другого типа недоступна для выпуска");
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
