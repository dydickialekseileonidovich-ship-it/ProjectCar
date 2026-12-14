# Автолиния — модель диспетчерской

## Основные классы

```mermaid
classDiagram
    FleetController --> FleetService
    FleetController --> ScheduleService
    ScheduleService --> FleetService
    ScheduleService --> TripPlan
    TripPlan --> Driver
    TripPlan --> Vehicle
    Shipment --> TripPlan
    FleetController --> Shipment
    FleetService --> Trip
    FleetService --> MaintenanceRecord
    Trip --> Driver
    Trip --> Vehicle
    MaintenanceRecord --> Vehicle
    Shipment --> Trip
    class FleetController {
        +getDashboard()
        +createShipment()
        +reserve()
        +depart()
        +finishTrip()
        +performMaintenance()
        +confirmDelivery()
    }
    class ScheduleService {
        +reserve() TripPlan
        +cancel() TripPlan
        +start() Trip
        +depart() Trip
        +setReturn() Trip
    }
    class FleetService {
        +startTrip() Trip
        +finishTrip() Trip
        +setDriverAbsence() Driver
        +performMaintenance() MaintenanceRecord
        +writeOffVehicle() MaintenanceRecord
        +getDriverWorkHoursReport()
        +getVehicleUsageReport()
    }
    class MaintenanceRecord {
        -Long id
        -Vehicle vehicle
        -LocalDateTime timestamp
        -String description
    }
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
    class TripPlan {
        LocalDateTime startTime
        LocalDateTime expectedEnd
    }
    class Trip {
        LocalDateTime expectedEnd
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
        reserve()
        releasePlan()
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
    DRIVERS ||--o{ TRIP_PLANS : reserves
    VEHICLES ||--o{ TRIP_PLANS : scheduled
    TRIP_PLANS |o--o| SHIPMENT : books
    TRIPS |o--o| SHIPMENT : fulfills
```

## Состояния автомобиля

Целевой порядок списания. После осмотра механик передаёт диспетчеру заключение с причиной списания. Диспетчер принимает окончательное решение. До решения машина недоступна для выпуска и бронирования. Без заключения механика списание запрещено. В текущем API эта проверка ещё не реализована.

```mermaid
stateDiagram-v2
    state "Готов к выезду" as AVAILABLE
    state "В рейсе" as IN_USE
    state "Требует ТО" as NEEDS_MAINTENANCE
    state "На ТО" as UNDER_MAINTENANCE
    state "Ожидает решения диспетчера" as WRITE_OFF_PENDING
    state "Списан" as WRITTEN_OFF
    [*] --> AVAILABLE
    AVAILABLE --> IN_USE : Выпуск
    IN_USE --> IN_USE : Дозаправка или ремонт в пути
    IN_USE --> NEEDS_MAINTENANCE : Возврат или прерывание рейса
    NEEDS_MAINTENANCE --> UNDER_MAINTENANCE : Начало ТО
    UNDER_MAINTENANCE --> AVAILABLE : ТО подтверждено
    AVAILABLE --> NEEDS_MAINTENANCE : Направить на осмотр
    UNDER_MAINTENANCE --> WRITE_OFF_PENDING : Механик рекомендует списание
    WRITE_OFF_PENDING --> UNDER_MAINTENANCE : Диспетчер вернул на доработку
    WRITE_OFF_PENDING --> WRITTEN_OFF : Диспетчер подтвердил списание
    WRITTEN_OFF --> [*]
```

## Состояния заявки

```mermaid
stateDiagram-v2
    [*] --> OPEN
    OPEN --> CANCELLED : Отмена диспетчером
    OPEN --> PLANNED : Бронирование
    PLANNED --> OPEN : Отмена плана
    PLANNED --> IN_TRANSIT : Фактический выезд
    OPEN --> IN_TRANSIT : Немедленный выезд
    IN_TRANSIT --> INTERRUPTED : Досрочное прерывание рейса
    IN_TRANSIT --> AWAITING_CONFIRMATION : Штатный возврат
    AWAITING_CONFIRMATION --> DELIVERED : Подтверждение доставки
```

## Планирование следующего рейса

```mermaid
sequenceDiagram
    actor D as Диспетчер
    participant S as График
    participant F as Автопарк
    D->>S: Уточнить возврат текущего рейса
    D->>S: Выбрать интервал, водителя и машину
    S->>S: Проверить пересечения, отсутствие, права и допуски
    alt Интервал доступен
        S-->>D: План сохранён
        D->>S: Подтвердить выезд в плановое время
        S->>F: Проверить готовность и начать рейс
        alt Водитель занят, машина не готова или нет допуска
            F-->>D: Отказ, план сохранён
        else Выезд разрешён
            F-->>D: Рейс начат, план снят
        end
    else Есть конфликт
        S-->>D: Выбрать другой интервал или экипаж
    end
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
    E -->|Да| G{Заявка открыта или связана с этим планом?}
    G -->|Нет| X
    G -->|Да| I{Опасный груз?}
    I -->|Нет| H[Начать рейс по заявке]
    I -->|Да| J{Подходят оба допуска и тип ТС?}
    J -->|Да| H
    J -->|Нет| X
```
