# Автолиния — диспетчерская грузоперевозок по Беларуси

## Основные классы

В заявке написано, что и куда везти. Рейс показывает, кто поехал и на какой машине. У каждой машины есть история работ. Стрелки показывают связи, а не порядок действий.

```mermaid
classDiagram
    class Shipment["Заявка"] {
        заказчик
        груз
        маршрут
    }
    class Trip["Рейс"] {
        выезд
        возврат
    }
    class Driver["Водитель"] {
        имя
        занятость
    }
    class Vehicle["Грузовик"] {
        госномер
        состояние
        датаТО
    }
    class MaintenanceRecord["Запись о работах"] {
        время
        описание
    }
    Shipment --> Trip : выполняется за рейс
    Trip --> Driver : кто едет
    Trip --> Vehicle : на чём
    Vehicle --> MaintenanceRecord : история
```

## Как устроена программа

Контроллер принимает действие с сайта. Один сервис ведёт график, другой отвечает за выпуск, возврат и обслуживание. План хранит время будущего рейса. В настройках хранится интервал ТО в месяцах. Календарь водителя проверяет рабочее время и отдых.

```mermaid
classDiagram
    class FleetController {
        getDashboard()
        reserve()
        startTrip()
    }
    class ScheduleService {
        reserve()
        depart()
        cancel()
    }
    class FleetService {
        startTrip()
        finishTrip()
        inspect()
        decideWriteOff()
    }
    class DriverCalendar {
        add()
        checkTrip()
        cancel()
    }
    ScheduleService --> DriverCalendar : проверка
    class TripPlan {
        startTime
        expectedEnd
        drivingMinutes
    }
    class ServiceSettings {
        intervalMonths
    }
    FleetController --> ScheduleService : график
    FleetController --> FleetService : автопарк
    ScheduleService --> TripPlan : сохраняет
    FleetService --> ServiceSettings : читает
```

## Состояния автомобиля

После рейса механик осматривает грузовик. Если всё исправно и срок ТО не наступил, машина готова к выезду. После полного ТО следующая дата отсчитывается от завершения работ.

```mermaid
stateDiagram-v2
    state "Готов к выезду" as Ready
    state "В рейсе" as Trip
    state "Короткий осмотр" as Check
    state "Эвакуация" as Tow
    state "Требует ТО" as Due
    state "На ТО" as Service
    state "Решение диспетчера" as Pending
    state "Списан" as Retired
    [*] --> Ready
    Ready --> Trip : Выезд
    Trip --> Check : Возврат
    Check --> Ready : Исправен
    Check --> Due : Дефект или срок ТО
    Ready --> Due : По плану или заявке
    Trip --> Tow : Серьёзная поломка
    Tow --> Due : Доставлен на базу
    Due --> Service : Начало работ
    Service --> Ready : ТО завершено
    Service --> Pending : Механик рекомендует списание
    Pending --> Retired : Диспетчер подтвердил списание
    Retired --> [*]
```

## Состояния заявки

Будущий рейс можно отменить, сохранив заявку. После обычного возврата диспетчер подтверждает доставку. Если рейс прерван, для повторной отправки оформляют новую заявку.

```mermaid
stateDiagram-v2
    state "Открыта" as Open
    state "В плане" as Plan
    state "В пути" as Road
    state "Ждёт подтверждения" as Check
    state "Доставлена" as Done
    state "Отменена" as Cancel
    state "Рейс прерван" as Stop
    [*] --> Open
    Open --> Cancel : Отмена заявки
    Open --> Plan : Назначить на потом
    Plan --> Open : Снять план
    Plan --> Road : Выезд
    Open --> Road : Выезд сразу
    Road --> Stop : Поломка
    Road --> Check : Возврат
    Check --> Done : Подтвердить
```

## Смены, отдых и отпуск

Смены можно повторить по дням недели. Отпуск одобряет диспетчер. Смены, рейсы и отсутствие видны в одном календаре.

```mermaid
flowchart TD
    A[Выбрать водителя и даты] --> B{Что планируем?}
    B -->|Смена| C[Выбрать дни и недели]
    B -->|Отдых| D[Указать дом или гостиницу]
    B -->|Отпуск| E[Проверить даты]
    C --> F{Есть конфликт?}
    D --> F
    E --> F
    F -->|Да| G[Изменить даты или назначения]
    F -->|Нет| H[Сохранить в графике]
```

## Планирование следующего рейса

Водитель вернётся в 14 часов. Ему можно заранее назначить поездку на 15 часов. Если он задержится, диспетчер дождётся его возвращения.

```mermaid
sequenceDiagram
    actor D as Диспетчер
    participant S as График
    participant F as Автопарк
    D->>S: Выбрать водителя, машину и время
    S->>S: Проверить смену, вождение, отдых и отпуск
    S-->>D: Сохранить план или сообщить о конфликте
    D->>F: Подтвердить выезд в назначенное время
    F-->>D: Начать рейс или объяснить причину отказа
```

## Поломка в пути

При серьёзной поломке диспетчер организует эвакуацию. Водитель может вернуться раньше машины, поэтому прибытие каждого подтверждают отдельно.

```mermaid
flowchart TD
    A{Можно продолжать рейс?}
    A -->|Да| B[Записать ремонт в пути]
    B --> C[Продолжить рейс]
    A -->|Нет| D[Прервать рейс]
    D --> E[Вернуть водителя]
    D --> F[Эвакуировать грузовик]
    E --> G[Подтвердить прибытие водителя]
    F --> H[Подтвердить доставку машины]
    H --> I[Направить на ТО]
```

## Связи в базе данных

Один водитель и один автомобиль могут выполнить много рейсов в разное время. Служебный рейс возможен без заявки. Настройки интервала ТО общие для парка и хранятся отдельно.

```mermaid
erDiagram
    DRIVERS ||--o{ DRIVER_PERIOD : "смены и отсутствие"
    DRIVERS ||--o{ DRIVER_CATEGORIES : "права"
    DRIVERS ||--o{ TRIPS : "выполняет"
    VEHICLES ||--o{ TRIPS : "используется"
    VEHICLES ||--o{ MAINTENANCE_RECORDS : "работы"
    TRIPS |o--o| SHIPMENT : "заявка"
    DRIVERS ||--o{ TRIP_PLANS : "график"
    VEHICLES ||--o{ TRIP_PLANS : "план"
    TRIP_PLANS |o--o| SHIPMENT : "бронь"
```
