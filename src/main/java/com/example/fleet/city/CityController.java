package com.example.fleet.city;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.*;
import java.util.*;

@RestController
@RequestMapping("/api/city")
public class CityController {
    private static final ZoneId MINSK = ZoneId.of("Europe/Minsk");
    private final JdbcTemplate db;
    private final ObjectMapper json;

    enum Kind {
        BUS("D"), ARTICULATED("DE"), TROLLEY("I"), ELECTRIC("D"), ARTICULATED_ELECTRIC("DE"),
        ARTICULATED_TROLLEY("I");
        final String license;
        Kind(String license) { this.license = license; }
    }

    record Route(long id, String number, boolean trolley, List<String> stops, Set<Integer> days, LocalTime from,
                 LocalTime until, int interval, boolean archived, Integer defaultTravelMinutes,
                 Map<Integer,Integer> segmentMinutes) {
        Route {
            if (defaultTravelMinutes == null) defaultTravelMinutes = interval;
            segmentMinutes = segmentMinutes == null ? Map.of() : Map.copyOf(segmentMinutes);
        }
    }
    record Vehicle(long id, String number, Kind kind, long route, LocalDate serviceDue,
                   boolean inspection, boolean broken, boolean archived) {}
    record Driver(long id, String name, Set<String> licenses, boolean archived) {}
    record Shift(long id, long vehicle, long driver, LocalDate date, LocalTime from, LocalTime until,
                 String status, LocalDateTime started, LocalDateTime ended) {
        LocalDateTime start() { return date.atTime(from); }
        LocalDateTime end() { return date.atTime(until); }
        boolean scheduled() { return status.equals("PLANNED") || status.equals("ACTIVE"); }
    }
    record Event(LocalDateTime time, long vehicle, String action, String note) {}
    enum AbsenceKind { VACATION, SICK }
    enum AbsenceStatus { REQUESTED, APPROVED, REJECTED, CANCELLED }

    record Absence(long id, long driver, AbsenceKind kind, LocalDate from, LocalDate until, AbsenceStatus status, LocalDate requestedOn) {
        boolean covers(LocalDate day) { return !day.isBefore(from) && !day.isAfter(until); }
        boolean overlaps(LocalDate start, LocalDate end) { return !start.isAfter(until) && !end.isBefore(from); }

        long daysInYear(int year) {
            var first = LocalDate.of(year, 1, 1);
            var last = LocalDate.of(year, 12, 31);
            if (!overlaps(first, last)) return 0;
            var start = from.isAfter(first) ? from : first;
            var end = until.isBefore(last) ? until : last;
            return java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1;
        }

        Absence withStatus(AbsenceStatus next) {
            return new Absence(id, driver, kind, from, until, next, requestedOn);
        }
    }

    record State(List<Route> routes, List<Vehicle> vehicles, List<Driver> drivers,
                 List<Shift> shifts, List<Event> events, List<Absence> absences) {
        State {
            if (absences == null) absences = new ArrayList<>();
        }
        State() { this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()); }
        long nextId() {
            return 1 + java.util.stream.LongStream.of(
                    routes.stream().mapToLong(Route::id).max().orElse(0),
                    vehicles.stream().mapToLong(Vehicle::id).max().orElse(0),
                    drivers.stream().mapToLong(Driver::id).max().orElse(0),
                    shifts.stream().mapToLong(Shift::id).max().orElse(0),
                    absences.stream().mapToLong(Absence::id).max().orElse(0)).max().orElse(0);
        }
    }
    record Command(String action, Long id, Long route, Long vehicle, Long driver, String number,
                   String name, String kind, List<String> stops, Set<Integer> days, Set<String> licenses,
                   LocalDate date, LocalTime from, LocalTime until, Integer interval, String note,
                   Boolean repeat, LocalDate endDate, Integer defaultTravelMinutes, Integer segment, Integer travelMinutes, Boolean cancelOverlappingShifts) {}

    public CityController(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
        db.execute("CREATE TABLE IF NOT EXISTS city_dispatch (id INTEGER PRIMARY KEY, payload CLOB NOT NULL)");
        db.update("INSERT INTO city_dispatch SELECT 1, ? WHERE NOT EXISTS (SELECT 1 FROM city_dispatch WHERE id=1)",
                write(new State()));
    }

    private String write(State state) {
        try { return json.writeValueAsString(state); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Не удалось сохранить данные", e); }
    }

    private State read(boolean lock) {
        String raw = db.queryForObject("SELECT payload FROM city_dispatch WHERE id=1" + (lock ? " FOR UPDATE" : ""), String.class);
        try { return json.readValue(raw, State.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Не удалось прочитать данные", e); }
    }

    @GetMapping
    public Map<String,Object> dashboard() {
        return Map.of("state", read(false), "now", LocalDateTime.now(MINSK).withSecond(0).withNano(0));
    }

    @PostMapping
    @Transactional
    public State update(@RequestBody Command c) {
        var s = read(true);
        var now = LocalDateTime.now(MINSK).withSecond(0).withNano(0);
        require(c.action != null, "Укажите действие");
        switch (c.action) {
            case "route" -> addRoute(s, c);
            case "routeSegment" -> updateRouteSegment(s, c);
            case "vehicle" -> addVehicle(s, c);
            case "driver" -> addDriver(s, c);
            case "shift" -> addShifts(s, c, now);
            case "requestVacation", "recordSick" -> addAbsence(s, c, now.toLocalDate());
            case "approveVacation", "rejectVacation", "cancelAbsence" -> changeAbsence(s, c, now.toLocalDate());
            case "archiveRoute", "archiveVehicle", "archiveDriver" -> archive(s, c);
            case "start", "finish", "cancel" -> changeShift(s, c, now);
            case "incident", "recover", "inspect", "service" -> maintain(s, c, now);
            default -> throw new IllegalArgumentException("Неизвестное действие");
        }
        db.update("UPDATE city_dispatch SET payload=? WHERE id=1", write(s));
        return s;
    }

    private void addRoute(State s, Command c) {
        String number = required(c.number, "Введите номер маршрута");
        require(s.routes.stream().noneMatch(r -> !r.archived && r.number.equalsIgnoreCase(number)), "Этот маршрут уже есть");
        require(c.stops != null && c.stops.size() >= 2 && c.stops.size() <= 80, "Укажите от 2 до 80 остановок");
        require(c.days != null && !c.days.isEmpty() && c.days.stream().allMatch(d -> d >= 1 && d <= 7), "Выберите дни работы");
        validHours(c.from, c.until);
        require(c.interval != null && c.interval >= 1 && c.interval <= 180, "Укажите интервал от 1 до 180 минут");
        if (c.defaultTravelMinutes != null) checkTravelMinutes(c.defaultTravelMinutes);
        s.routes.add(new Route(s.nextId(), number, "TROLLEY".equals(c.kind), c.stops.stream().map(x -> required(x, "Укажите название остановки")).toList(),
                c.days, c.from, c.until, c.interval, false, c.defaultTravelMinutes, Map.of()));
    }

    private void updateRouteSegment(State s, Command c) {
        var route = route(s, c.id);
        require(!route.archived, "Маршрут удалён");
        require(c.segment != null && c.segment >= 0 && c.segment < route.stops.size() - 1,
                "Участок между остановками не найден");
        var minutes = new HashMap<>(route.segmentMinutes);
        if (c.travelMinutes == null) {
            minutes.remove(c.segment);
        } else {
            checkTravelMinutes(c.travelMinutes);
            minutes.put(c.segment, c.travelMinutes);
        }
        replace(s.routes, route, new Route(route.id, route.number, route.trolley, route.stops, route.days,
                route.from, route.until, route.interval, false, route.defaultTravelMinutes, minutes));
    }

    private static void checkTravelMinutes(int minutes) {
        require(minutes >= 1 && minutes <= 180, "Время проезда должно быть от 1 до 180 минут");
    }

    private void addVehicle(State s, Command c) {
        var route = route(s, c.route);
        require(!route.archived, "Маршрут удалён");
        String number = required(c.number, "Введите бортовой номер");
        require(s.vehicles.stream().noneMatch(v -> !v.archived && v.number.equalsIgnoreCase(number)), "Бортовой номер уже используется");
        require(c.kind != null && c.date != null, "Выберите тип транспорта и дату ближайшего ТО");
        Kind kind = Kind.valueOf(c.kind);
        require(route.trolley == kind.license.equals("I"), "Троллейбус можно закрепить только за троллейбусным маршрутом");
        s.vehicles.add(new Vehicle(s.nextId(), number, kind, route.id, c.date, false, false, false));
    }

    private void addDriver(State s, Command c) {
        require(c.licenses != null && !c.licenses.isEmpty() && Set.of("D","DE","I").containsAll(c.licenses), "Укажите категории прав");
        s.drivers.add(new Driver(s.nextId(), required(c.name, "Введите имя водителя"), c.licenses, false));
    }

    private void addShifts(State s, Command c, LocalDateTime now) {
        var v = vehicle(s, c.vehicle);
        var d = driver(s, c.driver);
        var r = route(s, v.route);
        require(!v.archived && !d.archived && !r.archived, "Проверьте, что транспорт, водитель и маршрут действуют");
        require(d.licenses.contains(v.kind.license), "Для этого транспорта нужны права категории " + v.kind.license);
        validHours(c.from, c.until);
        require(c.date != null && !c.date.isBefore(now.toLocalDate()), "Укажите сегодняшнюю или будущую дату");
        require(!c.from.isBefore(r.from) && !c.until.isAfter(r.until), "Смена выходит за часы работы маршрута");
        require(Duration.between(c.from,c.until).toMinutes() <= 480, "Учебный лимит смены — 8 часов");
        long count = 0;
        for (int i = 0; i < (Boolean.TRUE.equals(c.repeat) ? 7 : 1); i++) {
            var date = c.date.plusDays(i);
            if (!r.days.contains(date.getDayOfWeek().getValue())) {
                require(Boolean.TRUE.equals(c.repeat), "Маршрут в этот день не работает");
                continue;
            }
            var shift = new Shift(s.nextId(), v.id, d.id, date, c.from, c.until, "PLANNED", null, null);
            require(!shift.start().isBefore(now), "Начало смены уже прошло");
            checkHours(s, shift, null);
            for (var existing : s.shifts) {
                if (existing.scheduled() && existing.vehicle == v.id && overlaps(shift.start(), shift.end(), existing.start(), existing.end()))
                    throw new IllegalArgumentException("Автобус уже назначен на это время");
            }
            s.shifts.add(shift);
            count++;
        }
        require(count > 0, "В выбранном периоде маршрут не работает");
    }

    private void checkHours(State s, Shift candidate, Long skip) {
        for (var absence : s.absences) {
            if (absence.driver == candidate.driver && absence.status == AbsenceStatus.APPROVED && absence.covers(candidate.date))
                throw new IllegalArgumentException((absence.kind == AbsenceKind.SICK ? "Водитель на больничном" : "Водитель в отпуске")
                        + " (" + absence.from + " — " + absence.until + ")");
        }
        LocalDate monday = candidate.date.with(DayOfWeek.MONDAY);
        long minutes = Duration.between(candidate.start(), candidate.end()).toMinutes();
        Set<LocalDate> workDays = new HashSet<>();
        workDays.add(candidate.date);
        for (var other : s.shifts) {
            if (other.driver != candidate.driver || Objects.equals(other.id, skip) || other.status.equals("CANCELLED")) continue;
            if (other.status.equals("PLANNED") && other.end().isBefore(LocalDateTime.now(MINSK))) continue;
            var start = other.started != null && other.started.isBefore(other.start()) ? other.started : other.start();
            var end = other.ended != null ? other.ended : other.end();
            if (end.isBefore(start)) continue;
            require(!overlaps(candidate.start().minusHours(12), candidate.end().plusHours(12), start, end),
                    "У водителя другая смена или не хватает 12 часов отдыха");
            if (!other.date.isBefore(monday) && other.date.isBefore(monday.plusDays(7))) {
                minutes += Duration.between(start, end).toMinutes();
                workDays.add(other.date);
            }
        }
        require(workDays.size() <= 5, "Оставьте водителю два выходных в этой неделе");
        require(minutes <= 2400, "Запланировано больше 40 часов за неделю");
    }

    private void changeShift(State s, Command c, LocalDateTime now) {
        Shift old = s.shifts.stream().filter(x -> Objects.equals(x.id, c.id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Смена не найдена"));
        String status;
        LocalDateTime started = old.started;
        LocalDateTime ended = old.ended;
        var v = vehicle(s, old.vehicle);
        switch (c.action) {
            case "start" -> {
                require(old.status.equals("PLANNED") && !now.isBefore(old.start()) && now.isBefore(old.end()), "Смену можно начать в её плановое время");
                require(!v.archived && !v.broken && !v.inspection && v.serviceDue.isAfter(now.toLocalDate()), "Транспорт ждёт осмотра, ремонта или ТО");
                require(s.shifts.stream().noneMatch(x -> x.status.equals("ACTIVE") && (x.vehicle == v.id || x.driver == old.driver)), "Транспорт или водитель уже на линии");
                checkHours(s, old, old.id);
                status = "ACTIVE";
                started = now;
            }
            case "finish" -> {
                require(old.status.equals("ACTIVE"), "Смена ещё не началась");
                status = "DONE";
                ended = now;
                replace(s.vehicles, v, new Vehicle(v.id,v.number,v.kind,v.route,v.serviceDue,true,v.broken,v.archived));
            }
            default -> {
                require(old.status.equals("PLANNED"), "Отменить можно только назначение");
                status = "CANCELLED";
            }
        }
        replace(s.shifts, old, new Shift(old.id,old.vehicle,old.driver,old.date,old.from,old.until,status,started,ended));
    }

    private void addAbsence(State s, Command c, LocalDate today) {
        var driver = driver(s, c.driver);
        require(!driver.archived, "Водитель удалён");
        require(c.date != null && c.endDate != null && !c.endDate.isBefore(c.date), "Укажите даты начала и окончания");
        boolean sick = c.action.equals("recordSick");
        var absence = new Absence(s.nextId(), driver.id, sick ? AbsenceKind.SICK : AbsenceKind.VACATION,
                c.date, c.endDate, sick ? AbsenceStatus.APPROVED : AbsenceStatus.REQUESTED, today);
        require(s.absences.stream().noneMatch(a -> a.driver == driver.id && a.kind == absence.kind &&
                (a.status == AbsenceStatus.REQUESTED || a.status == AbsenceStatus.APPROVED) && a.overlaps(c.date,c.endDate)),
                "У водителя уже есть такой период на выбранные даты");
        if (sick) {
            require(!hasActiveShift(s, absence, today), "Водитель на линии. Сначала завершите текущую смену");
            cancelAbsenceShifts(s, absence, today);
        } else {
            checkVacationNotice(absence, today);
            checkAllowance(s, absence);
        }
        s.absences.add(absence);
    }

    private void checkVacationNotice(Absence absence, LocalDate today) {
        LocalDate requestDate = absence.requestedOn == null ? today : absence.requestedOn;
        LocalDate minimum = requestDate.plusDays(14);
        require(!absence.from.isBefore(minimum), "Отпуск можно начать не раньше " +
                minimum.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")) +
                " (через 14 календарных дней после оформления)");
    }

    private boolean conflictsWithPlannedShift(Shift shift, Absence absence, LocalDate today) {
        return shift.driver == absence.driver && shift.status.equals("PLANNED") &&
                !shift.date.isBefore(today) && absence.covers(shift.date);
    }

    private void cancelAbsenceShifts(State s, Absence absence, LocalDate today) {
        for (int i = 0; i < s.shifts.size(); i++) {
            var shift = s.shifts.get(i);
            if (conflictsWithPlannedShift(shift, absence, today)) {
                s.shifts.set(i, new Shift(shift.id, shift.vehicle, shift.driver, shift.date, shift.from, shift.until,
                        "CANCELLED", null, null));
            }
        }
    }

    private boolean hasActiveShift(State s, Absence absence, LocalDate today) {
        return s.shifts.stream().anyMatch(x -> x.driver == absence.driver && x.status.equals("ACTIVE") &&
                absence.overlaps(x.date,today));
    }

    private void checkAllowance(State s, Absence request) {
        require(request.until.getYear() - request.from.getYear() <= 1, "Отпуск превышает 30 календарных дней в год");
        for (int year = request.from.getYear(); year <= request.until.getYear(); year++) {
            final int calendarYear = year;
            long used = s.absences.stream().filter(a -> a.driver == request.driver && a.kind == AbsenceKind.VACATION &&
                    a.status == AbsenceStatus.APPROVED && a.id != request.id).mapToLong(a -> a.daysInYear(calendarYear)).sum();
            require(used + request.daysInYear(year) <= 30, "В " + year + " году доступно дней отпуска: " + (30 - used));
        }
    }

    private void changeAbsence(State s, Command c, LocalDate today) {
        var a = s.absences.stream().filter(x -> Objects.equals(x.id,c.id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Период отсутствия не найден"));
        AbsenceStatus next;
        switch (c.action) {
            case "approveVacation" -> {
                require(a.status == AbsenceStatus.REQUESTED && !a.from.isBefore(today) &&
                        !driver(s,a.driver).archived, "Можно одобрить только актуальный запрос действующего водителя");
                checkVacationNotice(a, today);
                checkAllowance(s, a);
                require(!hasActiveShift(s, a, today), "Водитель на линии. Сначала завершите текущую смену");
                require(s.shifts.stream().noneMatch(x -> x.driver == a.driver && a.covers(x.date) &&
                        (x.status.equals("DONE") || x.status.equals("INTERRUPTED"))), "На эти даты уже есть отработанная смена");
                if (s.shifts.stream().anyMatch(x -> conflictsWithPlannedShift(x, a, today))) {
                    require(Boolean.TRUE.equals(c.cancelOverlappingShifts),
                            "На эти даты есть смены. Подтвердите их отмену при одобрении отпуска");
                    cancelAbsenceShifts(s, a, today);
                }
                next = AbsenceStatus.APPROVED;
            }
            case "rejectVacation" -> {
                require(a.status == AbsenceStatus.REQUESTED, "Запрос уже рассмотрен");
                next = AbsenceStatus.REJECTED;
            }
            default -> {
                require(a.status == AbsenceStatus.REQUESTED ||
                        (a.status == AbsenceStatus.APPROVED && a.from.isAfter(today)),
                        "Отменить можно запрос или период, который ещё не начался");
                next = AbsenceStatus.CANCELLED;
            }
        }
        replace(s.absences,a,a.withStatus(next));
    }

    private void maintain(State s, Command c, LocalDateTime now) {
        var v = vehicle(s, c.id);
        require(!v.archived, "Транспорт удалён");
        Shift active = s.shifts.stream().filter(x -> x.vehicle == v.id && x.status.equals("ACTIVE")).findFirst().orElse(null);
        String note = required(c.note, "Укажите результат или описание происшествия");
        boolean broken = v.broken;
        boolean inspection = v.inspection;
        LocalDate due = v.serviceDue;
        if (c.action.equals("incident")) {
            require(active != null, "Происшествие регистрируется во время работы на линии");
            broken = true;
            inspection = true;
            replace(s.shifts, active, new Shift(active.id,active.vehicle,active.driver,active.date,active.from,active.until,
                    "INTERRUPTED",active.started,now));
        } else {
            require(active == null, "Сначала завершите работу на линии");
            switch (c.action) {
                case "recover" -> {
                    require(broken, "Нет открытого происшествия");
                    broken = false;
                    inspection = true;
                }
                case "inspect" -> {
                    require(!broken, "Сначала подтвердите устранение происшествия");
                    inspection = false;
                }
                case "service" -> {
                    require(!broken && c.date != null && c.date.isAfter(now.toLocalDate()), "Закройте происшествие и укажите будущую дату следующего ТО");
                    due = c.date;
                    inspection = false;
                }
            }
        }
        replace(s.vehicles,v,new Vehicle(v.id,v.number,v.kind,v.route,due,inspection,broken,v.archived));
        s.events.add(new Event(now,v.id,c.action,note));
    }

    private void archive(State s, Command c) {
        switch (c.action) {
            case "archiveRoute" -> {
                var r = route(s,c.id);
                require(s.vehicles.stream().noneMatch(v -> v.route == r.id && !v.archived), "Сначала уберите с маршрута закреплённый транспорт");
                replace(s.routes,r,new Route(r.id,r.number,r.trolley,r.stops,r.days,r.from,r.until,r.interval,true,r.defaultTravelMinutes,r.segmentMinutes));
            }
            case "archiveVehicle" -> {
                var v = vehicle(s,c.id);
                require(s.shifts.stream().noneMatch(x -> x.vehicle == v.id && x.scheduled()), "Сначала завершите или отмените назначения машины");
                replace(s.vehicles,v,new Vehicle(v.id,v.number,v.kind,v.route,v.serviceDue,v.inspection,v.broken,true));
            }
            default -> {
                var d = driver(s,c.id);
                require(s.shifts.stream().noneMatch(x -> x.driver == d.id && x.scheduled()), "Сначала завершите или отмените назначения водителя");
                replace(s.drivers,d,new Driver(d.id,d.name,d.licenses,true));
            }
        }
    }

    private Route route(State s, Long id) { return s.routes.stream().filter(r -> Objects.equals(r.id,id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Маршрут не найден")); }
    private Vehicle vehicle(State s, Long id) { return s.vehicles.stream().filter(v -> Objects.equals(v.id,id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Транспорт не найден")); }
    private Driver driver(State s, Long id) { return s.drivers.stream().filter(d -> Objects.equals(d.id,id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Водитель не найден")); }
    private static boolean overlaps(LocalDateTime a, LocalDateTime b, LocalDateTime c, LocalDateTime d) { return a.isBefore(d) && c.isBefore(b); }
    private static <T> void replace(List<T> items,T old,T changed) { items.set(items.indexOf(old),changed); }
    private static void require(boolean valid,String message) { if (!valid) throw new IllegalArgumentException(message); }
    private static void validHours(LocalTime from, LocalTime until) { require(from != null && until != null && until.isAfter(from), "Конец должен быть позже начала в тот же день"); }
    private static String required(String value,String message) {
        require(value != null && !value.isBlank() && value.strip().length() <= 240, message + " (до 240 символов)");
        return value.strip();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error",e.getMessage()));
    }
}
