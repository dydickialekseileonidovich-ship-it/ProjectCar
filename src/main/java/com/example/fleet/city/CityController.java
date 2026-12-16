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
                 Map<Integer,Integer> segmentMinutes, Integer depotMinutes,
                 Integer firstDwell, Integer lastDwell) {
        Route {
            if (defaultTravelMinutes == null) defaultTravelMinutes = interval;
            segmentMinutes = segmentMinutes == null ? Map.of() : Map.copyOf(segmentMinutes);
            if (depotMinutes == null) depotMinutes = 10;
            if (firstDwell == null) firstDwell = 1;
            if (lastDwell == null) lastDwell = 1;
        }
    }
    record Vehicle(long id, String number, Kind kind, long route, LocalDate serviceDue,
                   boolean inspection, boolean broken, boolean archived) {}
    record Driver(long id, String name, Set<String> licenses, boolean archived, String passport) {}
    record Shift(long id, long vehicle, long driver, LocalDate date, LocalTime from, LocalTime until,
                 String status, LocalDateTime started, LocalDateTime ended) {
        LocalDateTime start() { return date.atTime(from); }
        LocalDateTime end() { return windowEnd(date, from, until); }
        LocalDate lastWorkDate() { return end().minusNanos(1).toLocalDate(); }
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

    record TerminalDwell(long route, LocalDate date, long shift, int visit, boolean first, int minutes) {}

    record StopAdjustment(long route, LocalDate date, long shift, int visit, Integer dwellMinutes, Integer travelMinutes) {}

    record State(List<Route> routes, List<Vehicle> vehicles, List<Driver> drivers,
                 List<Shift> shifts, List<Event> events, List<Absence> absences, List<TerminalDwell> terminalDwells, List<StopAdjustment> stopAdjustments) {
        State {
            if (absences == null) absences = new ArrayList<>();
            if (terminalDwells == null) terminalDwells = new ArrayList<>();
            if (stopAdjustments == null) stopAdjustments = new ArrayList<>();
        }
        State() { this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>()); }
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
                   Boolean repeat, LocalDate endDate, Integer defaultTravelMinutes, Integer segment, Integer travelMinutes, String passport, Integer depotMinutes, Integer firstDwell, Integer lastDwell,
                   Long shift, Integer visit, Boolean firstTerminal, Integer dwellMinutes) {}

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
            case "route", "editRoute" -> saveRoute(s, c, now);
            case "terminalDwell" -> setTerminalDwell(s, c);
            case "stopAdjustment" -> setStopAdjustment(s, c);
            case "routeSegment" -> updateRouteSegment(s, c);
            case "routeHours" -> updateRouteHours(s, c, now);
            case "vehicle" -> addVehicle(s, c);
            case "driver", "editDriver" -> saveDriver(s, c, now);
            case "shift" -> addShifts(s, c, now);
            case "requestVacation", "recordVacation", "recordSick" -> addAbsence(s, c, now);
            case "cancelAbsence" -> cancelAbsence(s, c.id, now.toLocalDate());
            case "archiveRoute", "archiveVehicle", "archiveDriver" -> archive(s, c);
            case "start", "finish", "cancel" -> changeShift(s, c, now);
            case "incident", "recover", "inspect", "service" -> maintain(s, c, now);
            default -> throw new IllegalArgumentException("Неизвестное действие");
        }
        db.update("UPDATE city_dispatch SET payload=? WHERE id=1", write(s));
        return s;
    }

    private void saveRoute(State s, Command c, LocalDateTime now) {
        Route old = c.action.equals("editRoute") ? route(s, c.id) : null;
        long id = old == null ? s.nextId() : old.id;
        String number = required(c.number, "Введите номер маршрута");
        require(old == null || !old.archived, "Маршрут удалён");
        require(s.routes.stream().noneMatch(r -> !r.archived && r.id != id && r.number.equalsIgnoreCase(number)), "Этот маршрут уже есть");
        require(c.stops != null && c.stops.size() >= 2 && c.stops.size() <= 80, "Укажите от 2 до 80 остановок");
        require(c.days != null && !c.days.isEmpty() && c.days.stream().allMatch(d -> d >= 1 && d <= 7), "Выберите дни работы");
        validHours(c.from, c.until);
        require(c.interval != null && c.interval >= 1 && c.interval <= 180, "Укажите интервал от 1 до 180 минут");
        if (c.defaultTravelMinutes != null) checkTravelMinutes(c.defaultTravelMinutes);
        if (c.depotMinutes != null) checkTravelMinutes(c.depotMinutes);
        if (c.firstDwell != null) checkTravelMinutes(c.firstDwell);
        if (c.lastDwell != null) checkTravelMinutes(c.lastDwell);
        boolean trolley = "TROLLEY".equals(c.kind);
        require(old == null || old.trolley == trolley ||
                s.vehicles.stream().noneMatch(v -> v.route == id && !v.archived),
                "Перед сменой типа маршрута уберите закреплённый транспорт");
        var stops = c.stops.stream().map(x -> required(x, "Укажите название остановки")).toList();
        var segments = new HashMap<Integer,Integer>();
        if (old != null) old.segmentMinutes.forEach((i, minutes) -> {
            if (i + 1 < stops.size() && old.stops.get(i).equals(stops.get(i)) &&
                    old.stops.get(i+1).equals(stops.get(i+1))) segments.put(i, minutes);
        });
        var updated = new Route(id, number, trolley, stops, c.days, c.from, c.until, c.interval, false,
                c.defaultTravelMinutes, segments, c.depotMinutes, c.firstDwell, c.lastDwell);
        if (old == null) s.routes.add(updated);
        else {
            checkRouteAssignments(s, updated, now);
            if (!old.stops.get(0).equals(stops.get(0)) || !old.stops.get(old.stops.size()-1).equals(stops.get(stops.size()-1)))
                s.terminalDwells.removeIf(entry -> entry.route == id);
            if (!old.stops.equals(stops)) s.stopAdjustments.removeIf(entry -> entry.route == id);
            replace(s.routes, old, updated);
        }
    }

    private void setTerminalDwell(State s, Command c) {
        var route = route(s, c.id);
        require(!route.archived && c.date != null && route.days.contains(c.date.getDayOfWeek().getValue()),
                "Маршрут не работает в выбранный день");
        require(c.shift != null && c.shift >= 0 && c.visit != null && c.visit >= 1 && c.visit <= 1440 &&
                c.firstTerminal != null, "Укажите прибытие на конечную");
        if (c.shift != 0) require(s.shifts.stream().anyMatch(x -> x.id == c.shift &&
                vehicle(s, x.vehicle).route == route.id && c.date.equals(routeServiceDay(route, x))),
                "Смена на эту дату не найдена");
        if (c.dwellMinutes != null) checkTravelMinutes(c.dwellMinutes);
        s.terminalDwells.removeIf(entry -> entry.route == route.id && entry.date.equals(c.date) &&
                entry.shift == c.shift && entry.visit == c.visit && entry.first == c.firstTerminal);
        if (c.dwellMinutes != null)
            s.terminalDwells.add(new TerminalDwell(route.id, c.date, c.shift, c.visit, c.firstTerminal, c.dwellMinutes));
    }

    private void setStopAdjustment(State s, Command c) {
        var route = route(s, c.id);
        require(!route.archived && c.date != null && route.days.contains(c.date.getDayOfWeek().getValue()),
                "Маршрут не работает в выбранный день");
        require(c.shift != null && c.shift >= 0 && c.visit != null && c.visit >= 0 && c.visit <= 1440,
                "Выберите остановку в расписании");
        if (c.shift != 0 && (c.dwellMinutes != null || c.travelMinutes != null))
            require(s.shifts.stream().anyMatch(x -> x.id == c.shift &&
                vehicle(s, x.vehicle).route == route.id && c.date.equals(routeServiceDay(route, x)) &&
                !Set.of("CANCELLED", "INTERRUPTED").contains(x.status)), "Смена на эту дату не найдена");
        if (c.dwellMinutes != null) checkTravelMinutes(c.dwellMinutes);
        if (c.travelMinutes != null) checkTravelMinutes(c.travelMinutes);

        s.stopAdjustments.removeIf(entry -> entry.route == route.id && entry.date.equals(c.date) &&
                entry.shift == c.shift && entry.visit == c.visit);
        int stopsPerLeg = route.stops.size() - 1;
        if (c.visit > 0 && c.visit % stopsPerLeg == 0) {
            int terminalVisit = c.visit / stopsPerLeg;
            s.terminalDwells.removeIf(entry -> entry.route == route.id && entry.date.equals(c.date) &&
                    entry.shift == c.shift && entry.visit == terminalVisit);
        }
        if (c.dwellMinutes != null || c.travelMinutes != null)
            s.stopAdjustments.add(new StopAdjustment(route.id, c.date, c.shift, c.visit, c.dwellMinutes, c.travelMinutes));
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
                route.from, route.until, route.interval, false, route.defaultTravelMinutes, minutes, route.depotMinutes, route.firstDwell, route.lastDwell));
    }

    private void updateRouteHours(State s, Command c, LocalDateTime now) {
        var route = route(s, c.id);
        require(!route.archived, "Маршрут удалён");
        validHours(c.from, c.until);
        if (c.depotMinutes != null) checkTravelMinutes(c.depotMinutes);
        var updated = new Route(route.id, route.number, route.trolley, route.stops, route.days,
                c.from, c.until, route.interval, false, route.defaultTravelMinutes, route.segmentMinutes,
                c.depotMinutes == null ? route.depotMinutes : c.depotMinutes, route.firstDwell, route.lastDwell);
        checkRouteAssignments(s, updated, now);
        replace(s.routes, route, updated);
    }

    private void checkRouteAssignments(State s, Route updated, LocalDateTime now) {
        for (var shift : s.shifts) {
            if (!shift.scheduled() || !shift.end().isAfter(now) || vehicle(s, shift.vehicle).route != updated.id) continue;
            var day = routeServiceDay(updated, shift);
            require(day != null && updated.days.contains(day.getDayOfWeek().getValue()),
                    "Новое время не покрывает назначенную смену от " + shift.date + ". Сначала измените назначения");
        }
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

    private void saveDriver(State s, Command c, LocalDateTime now) {
        require(c.licenses != null && !c.licenses.isEmpty() && Set.of("D","DE","I").containsAll(c.licenses), "Укажите категории прав");
        String passport = required(c.passport, "Введите серию и номер паспорта")
                .toUpperCase(Locale.ROOT).replaceAll("[\\s-]", "");
        require(passport.matches("[\\p{L}\\p{N}]{5,24}"), "Введите серию и номер паспорта буквами и цифрами");
        var old = c.action.equals("editDriver") ? driver(s, c.id) : null;
        require(old == null || !old.archived, "Водитель удалён");
        long id = old == null ? s.nextId() : old.id;
        require(s.drivers.stream().noneMatch(d -> d.id != id && passport.equals(d.passport)),
                "Водитель с таким паспортом уже есть в базе");
        if (old != null) {
            require(s.shifts.stream().noneMatch(x -> x.driver == id &&
                    (x.status.equals("ACTIVE") || x.status.equals("PLANNED") && x.end().isAfter(now)) &&
                    !c.licenses.contains(vehicle(s, x.vehicle).kind.license)),
                    "Эта категория нужна для назначенной смены. Сначала измените или отмените назначение");
        }
        var updated = new Driver(id, required(c.name, "Введите имя водителя"), c.licenses, false, passport);
        if (old == null) s.drivers.add(updated);
        else replace(s.drivers, old, updated);
    }

    private void addShifts(State s, Command c, LocalDateTime now) {
        var v = vehicle(s, c.vehicle);
        var d = driver(s, c.driver);
        var r = route(s, v.route);
        require(!v.archived && !d.archived && !r.archived, "Проверьте, что транспорт, водитель и маршрут действуют");
        require(d.licenses.contains(v.kind.license), "Для этого транспорта нужны права категории " + v.kind.license);
        validHours(c.from, c.until);
        require(c.date != null && !c.date.isBefore(now.toLocalDate()), "Укажите сегодняшнюю или будущую дату");

        long count = 0;
        for (int i = 0; i < (Boolean.TRUE.equals(c.repeat) ? 7 : 1); i++) {
            var date = c.date.plusDays(i);
            var shift = new Shift(s.nextId(), v.id, d.id, date, c.from, c.until, "PLANNED", null, null);
            require(!shift.end().isAfter(shift.start().plusHours(8)), "Учебный лимит смены — 8 часов");
            var serviceDay = routeServiceDay(r, shift);
            require(serviceDay != null, "Смена выходит за часы работы маршрута");
            if (!r.days.contains(serviceDay.getDayOfWeek().getValue())) {
                require(Boolean.TRUE.equals(c.repeat), "Маршрут в этот день не работает");
                continue;
            }
            require(!shift.start().isBefore(now), "Начало смены уже прошло");
            checkHours(s, shift, null, now);
            for (var existing : s.shifts) {
                if (existing.scheduled() && existing.vehicle == v.id && overlaps(shift.start(), shift.end(), existing.start(), existing.end()))
                    throw new IllegalArgumentException("Автобус уже назначен на это время");
            }
            s.shifts.add(shift);
            count++;
        }
        require(count > 0, "В выбранном периоде маршрут не работает");
    }

    private LocalDate routeServiceDay(Route route, Shift shift) {
        for (LocalDate day : List.of(shift.date, shift.date.minusDays(1))) {
            if (!shift.start().isBefore(day.atTime(route.from)) &&
                    !shift.end().isAfter(windowEnd(day, route.from, route.until))) return day;
        }
        return null;
    }

    private record WorkWindow(LocalDateTime start, LocalDateTime end) {}

    private void checkHours(State s, Shift candidate, Long skip, LocalDateTime now) {
        for (var absence : s.absences) {
            if (absence.driver == candidate.driver && absence.status == AbsenceStatus.APPROVED &&
                    absence.overlaps(candidate.date, candidate.lastWorkDate()))
                throw new IllegalArgumentException((absence.kind == AbsenceKind.SICK ? "Водитель на больничном" : "Водитель в отпуске")
                        + " (" + absence.from + " — " + absence.until + ")");
        }
        var work = new ArrayList<WorkWindow>();
        work.add(new WorkWindow(candidate.start(), candidate.end()));
        for (var other : s.shifts) {
            if (other.driver != candidate.driver || Objects.equals(other.id, skip) || other.status.equals("CANCELLED")) continue;
            if (other.status.equals("PLANNED") && !other.end().isAfter(now)) continue;
            var start = other.started != null ? other.started : other.start();
            var end = other.ended != null ? other.ended : other.end();
            if (other.status.equals("ACTIVE") && now.isAfter(end)) end = now;
            if (!end.isAfter(start)) continue;
            require(!overlaps(candidate.start().minusHours(12), candidate.end().plusHours(12), start, end),
                    "У водителя другая смена или не хватает 12 часов отдыха");
            work.add(new WorkWindow(start, end));
        }
        LocalDate monday = candidate.date.with(DayOfWeek.MONDAY);
        checkWeek(work, monday);
        if (!candidate.lastWorkDate().isBefore(monday.plusDays(7))) checkWeek(work, monday.plusDays(7));
    }

    private void checkWeek(List<WorkWindow> work, LocalDate monday) {
        long minutes = 0;
        int workDays = 0;
        for (int i = 0; i < 7; i++) {
            var day = monday.plusDays(i).atStartOfDay();
            var next = day.plusDays(1);
            long daily = 0;
            for (var window : work) {
                if (!overlaps(window.start, window.end, day, next)) continue;
                var start = window.start.isBefore(day) ? day : window.start;
                var end = window.end.isAfter(next) ? next : window.end;
                daily += Duration.between(start, end).toMinutes();
            }
            if (daily > 0) workDays++;
            minutes += daily;
        }
        require(workDays <= 5, "Оставьте водителю два выходных в этой неделе");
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
                require(driver(s, old.driver).licenses.contains(v.kind.license), "У водителя нет нужной категории прав");
                checkHours(s, old, old.id, now);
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

    private void addAbsence(State s, Command c, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        var driver = driver(s, c.driver);
        require(!driver.archived, "Водитель удалён");
        require(c.date != null && c.endDate != null && !c.endDate.isBefore(c.date), "Укажите даты начала и окончания");
        boolean sick = c.action.equals("recordSick");
        var absence = new Absence(s.nextId(), driver.id, sick ? AbsenceKind.SICK : AbsenceKind.VACATION,
                c.date, c.endDate, AbsenceStatus.APPROVED, today);
        require(s.absences.stream().noneMatch(a -> a.driver == driver.id && a.kind == absence.kind &&
                a.status == AbsenceStatus.APPROVED && a.overlaps(c.date,c.endDate)),
                "У водителя уже есть такой период на выбранные даты");
        if (sick) {
            if (absence.covers(today)) interruptShiftForSickLeave(s, driver.id, now);
        } else {
            var minimum = today.plusDays(14);
            require(!absence.from.isBefore(minimum), "Отпуск можно начать не раньше " +
                    minimum.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")) +
                    " (через 14 календарных дней после оформления)");
            checkAllowance(s, absence);
        }
        cancelAbsenceShifts(s, absence, today);
        s.absences.add(absence);
    }

    private void interruptShiftForSickLeave(State s, long driverId, LocalDateTime now) {
        var active = s.shifts.stream().filter(x -> x.driver == driverId && x.status.equals("ACTIVE")).findFirst();
        if (active.isEmpty()) return;
        var shift = active.get();
        var vehicle = vehicle(s, shift.vehicle);
        replace(s.shifts, shift, new Shift(shift.id, shift.vehicle, shift.driver, shift.date, shift.from, shift.until,
                "INTERRUPTED", shift.started, now));
        replace(s.vehicles, vehicle, new Vehicle(vehicle.id, vehicle.number, vehicle.kind, vehicle.route,
                vehicle.serviceDue, true, vehicle.broken, vehicle.archived));
        s.events.add(new Event(now, vehicle.id, "sickShift", "Смена прервана. Назначьте замену, если нужно продолжить работу на линии."));
    }

    private boolean conflictsWithPlannedShift(Shift shift, Absence absence, LocalDate today) {
        return shift.driver == absence.driver && shift.status.equals("PLANNED") &&
                !shift.lastWorkDate().isBefore(today) && absence.overlaps(shift.date, shift.lastWorkDate());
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

    private void checkAllowance(State s, Absence request) {
        require(request.until.getYear() - request.from.getYear() <= 1, "Отпуск превышает 30 календарных дней в год");
        for (int year = request.from.getYear(); year <= request.until.getYear(); year++) {
            final int calendarYear = year;
            long used = s.absences.stream().filter(a -> a.driver == request.driver && a.kind == AbsenceKind.VACATION &&
                    a.status == AbsenceStatus.APPROVED && a.id != request.id).mapToLong(a -> a.daysInYear(calendarYear)).sum();
            require(used + request.daysInYear(year) <= 30, "В " + year + " году доступно дней отпуска: " + (30 - used));
        }
    }

    private void cancelAbsence(State s, Long id, LocalDate today) {
        var a = s.absences.stream().filter(x -> Objects.equals(x.id,id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Период отсутствия не найден"));
        require(a.status == AbsenceStatus.REQUESTED ||
                (a.status == AbsenceStatus.APPROVED && a.from.isAfter(today)),
                "Можно отменить неоформленную заявку или период, который ещё не начался");
        replace(s.absences, a, a.withStatus(AbsenceStatus.CANCELLED));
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
                replace(s.routes,r,new Route(r.id,r.number,r.trolley,r.stops,r.days,r.from,r.until,r.interval,true,r.defaultTravelMinutes,r.segmentMinutes,r.depotMinutes,r.firstDwell,r.lastDwell));
            }
            case "archiveVehicle" -> {
                var v = vehicle(s,c.id);
                require(s.shifts.stream().noneMatch(x -> x.vehicle == v.id && x.scheduled()), "Сначала завершите или отмените назначения машины");
                replace(s.vehicles,v,new Vehicle(v.id,v.number,v.kind,v.route,v.serviceDue,v.inspection,v.broken,true));
            }
            default -> {
                var d = driver(s,c.id);
                require(s.shifts.stream().noneMatch(x -> x.driver == d.id && x.scheduled()), "Сначала завершите или отмените назначения водителя");
                replace(s.drivers,d,new Driver(d.id,d.name,d.licenses,true,d.passport));
            }
        }
    }

    private Route route(State s, Long id) { return s.routes.stream().filter(r -> Objects.equals(r.id,id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Маршрут не найден")); }
    private Vehicle vehicle(State s, Long id) { return s.vehicles.stream().filter(v -> Objects.equals(v.id,id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Транспорт не найден")); }
    private Driver driver(State s, Long id) { return s.drivers.stream().filter(d -> Objects.equals(d.id,id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Водитель не найден")); }
    private static boolean overlaps(LocalDateTime a, LocalDateTime b, LocalDateTime c, LocalDateTime d) { return a.isBefore(d) && c.isBefore(b); }
    private static <T> void replace(List<T> items,T old,T changed) { items.set(items.indexOf(old),changed); }
    private static void require(boolean valid,String message) { if (!valid) throw new IllegalArgumentException(message); }
    private static void validHours(LocalTime from, LocalTime until) {
        require(from != null && until != null && !until.equals(from), "Укажите разное время начала и окончания");
    }
    private static LocalDateTime windowEnd(LocalDate date, LocalTime from, LocalTime until) {
        return (until.isBefore(from) ? date.plusDays(1) : date).atTime(until);
    }
    private static String required(String value,String message) {
        require(value != null && !value.isBlank() && value.strip().length() <= 240, message + " (до 240 символов)");
        return value.strip();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error",e.getMessage()));
    }
}
