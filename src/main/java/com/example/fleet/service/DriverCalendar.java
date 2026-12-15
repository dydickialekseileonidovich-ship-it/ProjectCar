package com.example.fleet.service;

import com.example.fleet.model.*;
import com.example.fleet.model.DriverPeriod.Kind;
import com.example.fleet.repository.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@Transactional
public class DriverCalendar {
    private final DriverPeriodRepository periods;
    private final TripRepository trips;
    private final TripPlanRepository plans;
    private final EntityManager em;

    public DriverCalendar(DriverPeriodRepository periods, TripRepository trips, TripPlanRepository plans, EntityManager em) {
        this.periods = periods;
        this.trips = trips;
        this.plans = plans;
        this.em = em;
    }

    private record Window(LocalDateTime start, LocalDateTime end, int minutes) {
        Window(LocalDateTime start, LocalDateTime end) { this(start, end, 0); }
        boolean overlaps(Window other) {
            return start.isBefore(other.end) && end.isAfter(other.start);
        }
        boolean contains(Window other) {
            return !other.start.isBefore(start) && !other.end.isAfter(end);
        }
        boolean tooClose(Window other) {
            return start.isBefore(other.end.plusHours(12)) && end.plusHours(12).isAfter(other.start);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(Driver.FLEET_ZONE).truncatedTo(ChronoUnit.MINUTES);
    }

    private Driver lock(Long id) {
        Driver driver = em.find(Driver.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (driver == null) throw new IllegalArgumentException("Водитель не найден");
        return driver;
    }

    private Window window(DriverPeriod p) { return new Window(p.getStartTime(), p.getEndTime()); }

    private List<Window> tripsFor(Long driverId, Long skipTrip, Long skipPlan) {
        List<Window> work = new ArrayList<>();
        for (Trip t : trips.findByDriverId(driverId)) {
            if (t.getId().equals(skipTrip)) continue;
            LocalDateTime end = t.getEndTime();
            if (end == null) {
                end = t.getExpectedEnd();
                if (end == null || end.isBefore(now())) end = now();
            }
            if (t.getDriverReturnedAt() != null) end = t.getDriverReturnedAt();
            work.add(new Window(t.getStartTime(), end, minutes(t.getDrivingMinutes(), t.getStartTime(), end)));
        }
        for (TripPlan plan : plans.findByDriverId(driverId)) {
            if (!plan.getId().equals(skipPlan) && plan.getExpectedEnd().isAfter(now()))
                work.add(new Window(plan.getStartTime(), plan.getExpectedEnd(),
                        minutes(plan.getDrivingMinutes(), plan.getStartTime(), plan.getExpectedEnd())));
        }
        return work;
    }

    // A gap of at least 12 hours separates duties. Shorter gaps count within the same shift.
    private Window checkDuty(Window candidate, List<Window> existing) {
        Window duty = candidate;
        existing.sort(Comparator.comparing(Window::start));
        for (int i = existing.size() - 1; i >= 0; i--) {
            Window item = existing.get(i);
            if (item.start.isBefore(duty.start) && item.tooClose(duty))
                duty = new Window(item.start, duty.end);
        }
        for (Window item : existing) {
            if (item.end.isAfter(duty.end) && item.tooClose(duty))
                duty = new Window(duty.start, item.end);
        }
        if (duty.end.isAfter(duty.start.plusHours(12))) {
            var format = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
            long minutes = ChronoUnit.MINUTES.between(duty.start, duty.end);
            throw new IllegalStateException("Смена " + duty.start.format(format) + " — " + duty.end.format(format)
                    + " длится " + minutes / 60 + " ч " + minutes % 60 + " мин. Лимит — 12 ч. "
                    + "Сократите интервал или запланируйте новую смену после 12 ч отдыха");
        }
        return duty;
    }

    // Old trips have no separate driving log. Count their full elapsed time conservatively.
    private int minutes(Integer reported, LocalDateTime start, LocalDateTime end) {
        return reported == null ? (int) Math.max(0, ChronoUnit.MINUTES.between(start, end)) : reported;
    }

    private LocalDate monday(LocalDateTime time) {
        return time.toLocalDate().with(DayOfWeek.MONDAY);
    }

    // Simplified weekly rest: no more than six 24-hour periods between 45-hour breaks.
    private void checkWeeklyRest(Window candidate, List<Window> work) {
        LocalDateTime from = candidate.start, to = candidate.end;
        for (Window w : work.stream().sorted(Comparator.comparing(Window::end).reversed()).toList()) {
            if (w.end.plusHours(45).isAfter(from) && w.start.isBefore(from)) from = w.start;
        }
        for (Window w : work.stream().sorted(Comparator.comparing(Window::start)).toList()) {
            if (w.start.isBefore(to.plusHours(45)) && w.end.isAfter(to)) to = w.end;
        }
        if (to.isAfter(from.plusDays(6)))
            throw new IllegalStateException("Запланируйте непрерывный отдых не менее 45 часов после шести суток работы");
    }

    private void checkDriving(Window candidate, Window duty, List<Window> trips) {
        trips.add(candidate);
        trips.sort(Comparator.comparing(Window::start));
        Map<LocalDate, Integer> weekly = new HashMap<>();
        int total = 0, continuous = 0;
        Window previous = null;
        for (Window trip : trips) {
            weekly.merge(monday(trip.start), trip.minutes, Integer::sum);
            if (!duty.contains(trip)) continue;
            total += trip.minutes;
            if (total > 540) throw new IllegalStateException("За смену можно планировать до 9 часов вождения");
            if (previous == null || !trip.start.isBefore(previous.end.plusMinutes(45))) continuous = 0;
            int breaks = Math.max(0, (continuous + trip.minutes - 1) / 270);
            if (!trip.start.isBefore(candidate.start) &&
                    trip.start.plusMinutes(trip.minutes + 45L * breaks).isAfter(trip.end))
                throw new IllegalStateException("Не хватает времени на вождение и перерыв 45 минут. Измените время рейса");
            continuous += trip.minutes - breaks * 270;
            previous = trip;
        }
        LocalDate week = monday(candidate.start);
        int minutes = weekly.get(week);
        if (minutes > 56 * 60) throw new IllegalStateException("Превышено 56 часов вождения за неделю");
        if (minutes + Math.max(weekly.getOrDefault(week.minusWeeks(1), 0),
                weekly.getOrDefault(week.plusWeeks(1), 0)) > 90 * 60)
            throw new IllegalStateException("Превышено 90 часов вождения за две соседние недели");
    }

    public void checkTrip(Long driverId, LocalDateTime start, LocalDateTime end, Long skipTrip, Long skipPlan, Integer driving) {
        if (end == null || !end.isAfter(start)) throw new IllegalArgumentException("Укажите плановый возврат после выезда");
        if (driving == null || driving <= 0 || driving > 540)
            throw new IllegalArgumentException("Укажите вождение от 1 до 540 минут за рейс");
        Window candidate = new Window(start, end, driving);
        List<Window> work = tripsFor(driverId, skipTrip, skipPlan);
        var drivingWindows = new ArrayList<>(work);
        if (work.stream().anyMatch(candidate::overlaps))
            throw new IllegalStateException("Интервал пересекается с другим рейсом водителя");
        for (DriverPeriod period : periods.findByDriver_Id(driverId)) {
            Window slot = window(period);
            if (period.getKind() != Kind.SHIFT) {
                if (candidate.overlaps(slot)) throw new IllegalStateException("В это время у водителя отдых или отпуск");
            } else {
                if (candidate.tooClose(slot) && !slot.contains(candidate))
                    throw new IllegalStateException("Рейс должен поместиться в смену. Между сменами нужно 12 часов отдыха");
                work.add(slot);
            }
        }
        Window duty = checkDuty(candidate, work);
        checkDriving(candidate, duty, drivingWindows);
        checkWeeklyRest(candidate, work);
    }

    public void checkImmediateAbsence(Long driverId, LocalDateTime until) {
        lock(driverId);
        Window absence = new Window(now(), until);
        if (plans.findByDriverId(driverId).stream().anyMatch(p -> absence.overlaps(new Window(p.getStartTime(), p.getExpectedEnd())))
                || periods.findByDriver_Id(driverId).stream().anyMatch(p -> absence.overlaps(window(p))))
            throw new IllegalStateException("Отсутствие пересекается с графиком. Сначала измените назначения");
    }

    public List<DriverPeriod> add(Long driverId, Kind kind, LocalDateTime start, LocalDateTime end,
                                  int weeks, Set<Integer> weekdays) {
        return add(driverId, kind, start, end, weeks, weekdays, "Дома");
    }

    public List<DriverPeriod> add(Long driverId, Kind kind, LocalDateTime start, LocalDateTime end,
                                  int weeks, Set<Integer> weekdays, String location) {
        Driver driver = lock(driverId);
        if (kind == Kind.REST && (location == null || location.length() > 160 ||
                !("Дома".equals(location) || location.startsWith("Гостиница · ") && location.length() > "Гостиница · ".length())))
            throw new IllegalArgumentException("Укажите место отдыха");
        if (start.isBefore(now())) throw new IllegalArgumentException("Для нового периода выберите текущее или будущее время");
        if (!end.isAfter(start) || !end.isAfter(now()))
            throw new IllegalArgumentException("Конец периода должен быть позже начала и текущего времени");
        if (weeks < 1 || weeks > 52 || weekdays.stream().anyMatch(day -> day < 1 || day > 7))
            throw new IllegalArgumentException("Выберите от 1 до 52 недель и корректные дни недели");
        if (kind == Kind.SHIFT && end.isAfter(start.plusHours(12)))
            throw new IllegalArgumentException("Одна смена может длиться не более 12 часов");
        List<DriverPeriod> all = periods.findByDriver_Id(driverId);
        List<Window> work = tripsFor(driverId, null, null);
        all.stream().filter(p -> p.getKind() == Kind.SHIFT).map(this::window).forEach(work::add);
        List<DriverPeriod> added = new ArrayList<>();
        int count = kind == Kind.SHIFT ? weeks * 7 : 1;
        for (int offset = 0; offset < count; offset++) {
            LocalDateTime from = start.plusDays(offset);
            if (kind == Kind.SHIFT && !(weekdays.isEmpty() ? offset % 7 == 0 : weekdays.contains(from.getDayOfWeek().getValue())))
                continue;
            Window candidate = new Window(from, end.plusDays(offset));
            if (driver.getCurrentAbsence() != null && from.isBefore(driver.getUnavailableUntil()))
                throw new IllegalStateException("Период пересекается с текущим отсутствием водителя");
            for (DriverPeriod p : all) {
                Window other = window(p);
                if (candidate.overlaps(other) || kind == Kind.SHIFT && p.getKind() == Kind.SHIFT && candidate.tooClose(other))
                    throw new IllegalStateException("Конфликт в графике на " + from.toLocalDate() + ". Проверьте пересечения и 12 часов отдыха");
            }
            for (Window trip : work) {
                if (kind == Kind.SHIFT ? candidate.tooClose(trip) && !candidate.contains(trip) : candidate.overlaps(trip))
                    throw new IllegalStateException("Конфликт с рейсом от " + trip.start.toLocalDate());
            }
            if (driver.isBusy() && kind != Kind.SHIFT &&
                    trips.findByDriverIdAndEndTimeIsNull(driverId).filter(t -> t.getExpectedEnd() == null ||
                            !t.getExpectedEnd().isAfter(now())).isPresent())
                throw new IllegalStateException("Сначала уточните возврат текущего рейса");
            if (driver.isBusy() && from.isBefore(now().plusMinutes(1)) && kind != Kind.SHIFT)
                throw new IllegalStateException("Водитель в рейсе");
            if (kind == Kind.SHIFT) {
                checkWeeklyRest(candidate, work);
                work.add(candidate);
            }
            DriverPeriod item = new DriverPeriod(driver, kind, candidate.start, candidate.end);
            if (kind == Kind.REST) item.setLocation(location.strip());
            all.add(item);
            added.add(item);
        }
        return periods.saveAll(added);
    }

    public DriverPeriod cancel(Long id) {
        DriverPeriod item = periods.findById(id).orElseThrow(() -> new IllegalArgumentException("Период не найден"));
        lock(item.getDriverId());
        if (!item.getEndTime().isAfter(now()) || item.getKind() == Kind.SHIFT && !item.getStartTime().isAfter(now()))
            throw new IllegalStateException("Начавшуюся смену или завершённый период отменить нельзя");
        periods.delete(item);
        return item;
    }

    @Transactional(readOnly = true)
    public List<DriverPeriod> list() { return periods.findAll(); }
}
