package com.example.fleet.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Version;

@Entity
public class ServiceSettings {
    @Id private Long id = 1L;
    @Version private long version;
    private int intervalMonths = 6;

    public int getIntervalMonths() { return intervalMonths; }
    public void setIntervalMonths(int months) {
        if (months < 1 || months > 120)
            throw new IllegalArgumentException("Интервал ТО должен быть от 1 до 120 месяцев");
        intervalMonths = months;
    }
}
