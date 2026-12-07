# Автолиния — модель диспетчерской

## Основные классы

```mermaid
classDiagram
    FleetController --> FleetService
    FleetController --> Shipment
    FleetService --> Trip
    FleetService --> MaintenanceRecord
    Trip --> Driver
    Trip --> Vehicle
    MaintenanceRecord --> Vehicle
    Shipment --> Trip
    class Driver {
        CargoPermit cargoPermit
        boolean busy
        DriverAbsence absence
        LocalDateTime unavailableUntil
        getCurrentAbsence()
    }
    class Vehicle {
        CargoPermit cargoPermit
        VehicleCategory category
        LocalDateTime maintenanceStartedAt
        getStatus()
    }
    class Trip {
        LocalDateTime startTime
        LocalDateTime endTime
        String endReason
    }
    class Shipment {
        String customer
        String origin
        String destination
        String cargo
        String cargoClass
        String unNumber
        String carriageMode
        String requiredVehicleType
        LocalDateTime due
        dispatch()
        cancel()
        confirmDelivery()
    }
```

## Связи в базе данных

Рейсу нужны один водитель и одна машина. Привязка заявки к рейсу необязательна для обеих сторон. Служебный рейс обходится без заявки.

```mermaid
erDiagram
    DRIVERS ||--o{ DRIVER_CATEGORIES : categories
    DRIVERS ||--o{ TRIPS : drives
    VEHICLES ||--o{ TRIPS : assigned
    VEHICLES ||--o{ MAINTENANCE_RECORDS : history
    TRIPS |o--o| SHIPMENT : fulfills
```

## Состояния автомобиля

API показывает «На ТО», когда у ожидающей обслуживания машины записано время начала работ. Постановка и подтверждение создают отдельные записи журнала.

```mermaid
stateDiagram-v2
    [*] --> AVAILABLE
    AVAILABLE --> IN_USE : Выпуск
    IN_USE --> IN_USE : Дозаправка или ремонт в пути
    IN_USE --> NEEDS_MAINTENANCE : Возврат или поломка
    NEEDS_MAINTENANCE --> UNDER_MAINTENANCE : Поставить на ТО
    UNDER_MAINTENANCE --> AVAILABLE : Подтвердить прохождение ТО
    AVAILABLE --> WRITTEN_OFF : Списание
    IN_USE --> WRITTEN_OFF : Списание с закрытием рейса
    NEEDS_MAINTENANCE --> WRITTEN_OFF : Списание
    UNDER_MAINTENANCE --> WRITTEN_OFF : Списание
    WRITTEN_OFF --> [*]
```

## Состояния заявки

```mermaid
stateDiagram-v2
    [*] --> OPEN
    OPEN --> CANCELLED : Отмена диспетчером
    OPEN --> IN_TRANSIT : Назначен рейс
    IN_TRANSIT --> INTERRUPTED : Поломка с остановкой или списание
    IN_TRANSIT --> AWAITING_CONFIRMATION : Штатный возврат
    AWAITING_CONFIRMATION --> DELIVERED : Подтверждение доставки
```

## Штатный возврат и последующие действия

После штатного возврата по заявке диспетчер отдельно подтверждает доставку. ТО проходит независимо от этого подтверждения. Для служебного рейса выполняется только ветвь обслуживания машины.

```mermaid
sequenceDiagram
    actor D as Диспетчер
    participant A as API
    D->>A: Завершить активный рейс
    A-->>D: Водитель свободен, машина требует ТО
    par По заявке
        D->>A: Подтвердить доставку
        A-->>D: Заявка доставлена
    and По автомобилю
        D->>A: Поставить на ТО
        A-->>D: Машина на ТО, выпуск закрыт
        D->>A: Указать результат и подтвердить ТО
        A-->>D: Машина готова к выезду
    end
```

## Допуск к рейсу

```mermaid
flowchart TD
    A[Выбор машины и водителя] --> B{Машина готова к выезду?}
    B -->|Нет| X[Выпуск заблокирован]
    B -->|Да| C{Водитель свободен и доступен?}
    C -->|Нет| X
    C -->|Да| D{Есть нужная категория?}
    D -->|Нет| X
    D -->|Да| E{Выбрана заявка?}
    E -->|Нет| F[Начать служебный рейс]
    E -->|Да| G{Заявка открыта?}
    G -->|Нет| X
    G -->|Да| I{Опасный груз?}
    I -->|Нет| H[Начать рейс по заявке]
    I -->|Да| J{Подходят оба допуска и тип ТС?}
    J -->|Да| H
    J -->|Нет| X
```
