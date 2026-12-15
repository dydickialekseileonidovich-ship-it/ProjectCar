# Автолиния · городская диспетчерская

## Основные классы

```mermaid
classDiagram
    class Route["Маршрут"] {
        номер
        остановки
        расписание
    }
    class Vehicle["Транспорт"] {
        бортовойНомер
        тип
        датаТО
    }
    class Driver["Водитель"] {
        имя
        категорииПрав
    }
    class Shift["Смена"] {
        дата
        начало
        конец
    }
    Vehicle --> Route : закреплён
    Shift --> Vehicle : машина
    Shift --> Driver : водитель
```

## Выезд и происшествие

```mermaid
stateDiagram-v2
    state "Готов к выпуску" as Ready
    state "На линии" as Line
    state "Ожидает осмотра" as Check
    state "Снят с линии" as Broken
    state "Требует ТО" as Service
    [*] --> Ready
    Ready --> Line : Диспетчер выпустил
    Line --> Check : Смена завершена
    Check --> Ready : Осмотр пройден
    Line --> Broken : ЧП и прерывание смены
    Broken --> Check : Причина устранена
    Ready --> Service : Наступил срок ТО
    Check --> Service : Наступил срок ТО
    Service --> Ready : ТО завершено
```
