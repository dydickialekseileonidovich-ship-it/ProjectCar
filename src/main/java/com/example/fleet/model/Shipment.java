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
    private boolean cancelled;
    private boolean delivered;
    @OneToOne
    @JoinColumn(unique = true)
    private Trip trip;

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
        if (trip != null || cancelled) throw new IllegalStateException("Заявка уже обработана");
    }

    public void dispatch(Trip trip) {
        requireOpen();
        this.trip = trip;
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
