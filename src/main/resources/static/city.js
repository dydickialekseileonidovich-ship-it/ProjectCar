'use strict';

const $ = id => document.getElementById(id);
const sections = {overview:'Обзор смены', routes:'Маршруты', timetable:'Прибытие на остановки', fleet:'Транспорт', drivers:'Водители',
    shifts:'График работы', absences:'Отпуск и больничные', service:'ТО и происшествия'};
const kinds = {
    BUS:['Обычный автобус','D'], ARTICULATED:['Автобус-гармошка','DE'],
    TROLLEY:['Троллейбус','I'], ELECTRIC:['Электробус','D'],
    ARTICULATED_ELECTRIC:['Сочленённый электробус','DE'], ARTICULATED_TROLLEY:['Сочленённый троллейбус','I']
};
const labels = {PLANNED:'Запланирована', ACTIVE:'На линии', DONE:'Завершена', INTERRUPTED:'Прервана', CANCELLED:'Отменена',
    sickShift:'Смена прервана · больничный', incident:'ЧП на линии', recover:'Причина устранена', inspect:'Осмотр пройден', service:'ТО завершено'};
const days = ['Пн','Вт','Ср','Чт','Пт','Сб','Вс'];
const compareText = new Intl.Collator('ru',{numeric:true,sensitivity:'base'}).compare;
let state;
let today;
let selectedTerminalVisit;

function notice(message, error = false) {
    $('message').textContent = message;
    $('message').hidden = !message;
    $('message').classList.toggle('error', error);
}

async function request(path, body) {
    const options = {};
    if (body !== undefined) {
        const token = await (await fetch('/auth/csrf')).json();
        Object.assign(options, {method:'POST', headers:{'Content-Type':'application/json','X-CSRF-TOKEN':token.token}, body:JSON.stringify(body)});
    }
    const response = await fetch(path,options);
    if (response.status === 401) {
        location.replace('/login.html');
        throw Error('Войдите в систему');
    }
    if (path === '/logout' && response.ok) { location.replace('/login.html'); return; }
    const result = await response.json();
    if (!response.ok) throw Error(result.error || 'Операцию выполнить не удалось');
    return result;
}

function navigate() {
    const section = location.hash.slice(1);
    const current = Object.hasOwn(sections, section) ? section : 'overview';
    $('title').textContent = sections[current];
    for (const id of Object.keys(sections)) $(id).hidden = current !== id;
    for (const link of document.querySelectorAll('nav a')) {
        if (link.hash === '#' + current) link.setAttribute('aria-current','page');
        else link.removeAttribute('aria-current');
    }
    notice('');
}

function el(tag, text, className) {
    const node = document.createElement(tag);
    if (text) node.textContent = text;
    if (className) node.className = className;
    return node;
}

function action(label, command, style = 'secondary', question) {
    const button = el('button',label,style);
    button.type = 'button';
    button.onclick = async () => {
        if (question && !confirm(question)) return;
        button.disabled = true;
        await save(command);
        button.disabled = false;
    };
    return button;
}

function row(title, details, ...actions) {
    const result = el('div',null,'row');
    const info = el('div');
    info.append(el('strong',title));
    for (const detail of details) info.append(el('small',detail));
    result.append(info);
    if (actions.length) {
        const controls = el('div',null,'actions');
        controls.append(...actions);
        result.append(controls);
    }
    return result;
}

function list(id, rows, empty) {
    $(id).replaceChildren(...(rows.length ? rows : [el('p',empty,'empty')]));
}

function fill(id, items, label, empty = 'Нет записей') {
    const select = $(id);
    const previous = select.value;
    select.replaceChildren(...items.map(item => new Option(label(item),item.id)));
    if (!items.length) select.add(new Option(empty,''));
    if (items.some(item => String(item.id) === previous)) select.value = previous;
}

function fillFilter(id, items, label, allLabel) {
    fill(id,[{id:''},...items],item => item.id === '' ? allLabel : label(item));
}

function matching(filter, value) {
    return !$(filter).value || $(filter).value === String(value);
}

function searchText(value) {
    return value.trim().toLocaleLowerCase('ru').replaceAll('ё','е');
}

const time = value => value?.slice(0,5) || '';
const dateText = value => value.split('-').reverse().join('.');
const route = id => state.routes.find(r => r.id === id);
const vehicle = id => state.vehicles.find(v => v.id === id);
const driver = id => state.drivers.find(d => d.id === id);
const available = items => items.filter(item => !item.archived);
const vehicleLabel = v => kinds[v.kind][0] + ' № ' + v.number + ' · маршрут ' + route(v.route).number;

function vehicleStatus(v) {
    if (state.shifts.some(s => s.vehicle === v.id && s.status === 'ACTIVE')) return 'На линии';
    if (v.broken) return 'Снят с линии после ЧП';
    if (v.serviceDue <= today) return 'Требует ТО';
    if (v.inspection) return 'Ожидает осмотра';
    return 'Готов к выпуску';
}

function formatArrival(minutes) {
    const clock = [Math.floor(minutes / 60) % 24, minutes % 60].map(n => String(n).padStart(2,'0')).join(':');
    const plusDays = Math.floor(minutes / 1440);
    return plusDays ? clock + ' (+' + plusDays + ' дн.)' : clock;
}

function routeTravel(route, open) {
    const details = el('details',null,'route-travel');
    details.dataset.route = route.id;
    details.open = open;
    details.append(el('summary','Время между остановками'));
    details.append(el('p','По умолчанию ' + route.defaultTravelMinutes + ' мин. Очистите поле участка и сохраните, чтобы вернуть это значение.','hint'));
    let arrival = minuteOfDay(route.from);
    details.append(el('p','Первое отправление в ' + formatArrival(arrival) + ' · ' + route.stops[0],'hint'));
    for (let segment = 0; segment < route.stops.length - 1; segment++) {
        const custom = route.segmentMinutes[segment];
        arrival += (segment === 0 ? 0 : 1) + (custom ?? route.defaultTravelMinutes);
        const form = el('form',null,'route-segment');
        const names = (segment + 1) + '. ' + route.stops[segment] + ' → ' + (segment + 2) + '. ' + route.stops[segment + 1];
        const description = el('div');
        description.append(el('strong',names),el('small','Прибытие первого рейса · ' + formatArrival(arrival)));
        const input = el('input');
        Object.assign(input,{type:'number',min:1,max:180,step:1,placeholder:String(route.defaultTravelMinutes),
            value:custom ?? ''});
        input.setAttribute('aria-label','Время в минутах · ' + names);
        const button = el('button','Сохранить','secondary');
        form.append(description,input,button);
        form.onsubmit = async event => {
            event.preventDefault();
            button.disabled = true;
            try {
                await save({action:'routeSegment',id:route.id,segment,
                    travelMinutes:input.value === '' ? null : Number(input.value)});
            } finally { button.disabled = false; }
        };
        details.append(form);
    }
    return details;
}

function hoursLabel(from, until) {
    return time(from) + '–' + time(until) + (time(until) < time(from) ? ' (+1 день)' : '');
}

function endpoints(route) {
    return 'Начало · ' + route.stops[0] + ' → Конец · ' + route.stops.at(-1);
}

function routeHours(route) {
    const details = el('details',null,'route-travel');
    details.append(el('summary','Изменить часы маршрута и время до депо'));
    const form = el('form');
    const fields = el('div',null,'pair');
    const inputs = [];
    for (const [label,value] of [['Начало движения',route.from],['Конец движения',route.until]]) {
        const field = el('label',label);
        const input = el('input');
        Object.assign(input,{type:'time',required:true,value:time(value)});
        field.append(input);
        fields.append(field);
        inputs.push(input);
    }
    const depotLabel = el('label','От конечной до депо, минут');
    const depot = el('input');
    Object.assign(depot,{type:'number',min:1,max:180,required:true,value:route.depotMinutes});
    depotLabel.append(depot);
    const button = el('button','Сохранить часы','secondary');
    form.append(fields,depotLabel,button);
    form.onsubmit = async event => {
        event.preventDefault();
        button.disabled = true;
        try {
            await save({action:'routeHours',id:route.id,from:inputs[0].value,until:inputs[1].value,depotMinutes:Number(depot.value)});
        } finally { button.disabled = false; }
    };
    details.append(form);
    return details;
}

function editRoute(route) {
    const form = $('routeForm');
    form.reset();
    form.dataset.action = route ? 'editRoute' : 'route';
    $('routeFormTitle').textContent = route ? 'Изменить маршрут' : 'Добавить маршрут';
    $('submitRoute').textContent = route ? 'Сохранить маршрут' : 'Добавить маршрут';
    $('cancelRouteEdit').hidden = !route;
    if (!route) return;
    Object.assign(form.elements.id,{value:route.id});
    for (const field of ['number','interval','defaultTravelMinutes','depotMinutes','firstDwell','lastDwell'])
        form.elements[field].value = route[field];
    form.elements.kind.value = route.trolley ? 'TROLLEY' : 'BUS';
    form.elements.from.value = time(route.from);
    form.elements.until.value = time(route.until);
    form.elements.stops.value = route.stops.join('\n');
    for (const box of form.querySelectorAll('[name="days"]')) box.checked = route.days.includes(Number(box.value));
    form.elements.number.focus();
}

function renderRoutes() {
    const open = new Set([...$('routeList').querySelectorAll('details[open]')].map(node => Number(node.dataset.route)));
    const query = searchText($('routeSearch').value);
    const entries = available(state.routes).filter(r => matching('routeFilterKind',r.trolley ? 'TROLLEY' : 'BUS') &&
        [r.number,...r.stops].some(value => searchText(value).includes(query)));
    entries.sort((a,b) => ($('routeSort').value === 'interval' ? a.interval - b.interval : 0) || compareText(a.number,b.number));
    const routes = entries.map(r => {
        const item = el('article');
        const timetable = el('button','Прибытие','secondary');
        timetable.type = 'button';
        timetable.onclick = () => {
            $('timetableRoute').value = String(r.id);
            renderTimetable(true);
            location.hash = 'timetable';
        };
        const edit = el('button','Изменить маршрут','secondary');
        edit.type = 'button';
        edit.onclick = () => editRoute(r);
        item.append(row('Маршрут ' + r.number,[
            r.trolley ? 'Троллейбусный' : 'Автобусный',
            [...r.days].sort().map(d => days[d-1]).join(', ') + ' · ' + hoursLabel(r.from,r.until) + ' · отправления каждые ' + r.interval + ' мин',
            endpoints(r),
            'Стоянка на конечных · ' + r.firstDwell + ' / ' + r.lastDwell + ' мин',
            r.stops.join(' → ')
        ],timetable,edit,action('Удалить',{action:'archiveRoute',id:r.id},'remove','Убрать маршрут из списка?')));
        item.append(routeHours(r),routeTravel(r,open.has(r.id)));
        return item;
    });
    list('routeList',routes,available(state.routes).length ? 'Маршруты по этим условиям не найдены.' : 'Добавьте маршрут с остановками.');
}

function driverLabel(driver) {
    const duplicate = state.drivers.some(d => d.id !== driver.id && searchText(d.name) === searchText(driver.name));
    return duplicate ? driver.name + ' · № ' + driver.id : driver.name;
}

function editDriver(driver) {
    const form = $('driverForm');
    form.dataset.action = driver ? 'editDriver' : 'driver';
    form.elements.id.value = driver?.id ?? '';
    form.elements.name.value = driver?.name ?? '';
    form.elements.passport.value = driver?.passport ?? '';
    for (const input of form.querySelectorAll('[name="licenses"]')) input.checked = !!driver?.licenses.includes(input.value);
    $('driverFormTitle').textContent = driver ? 'Изменить водителя' : 'Добавить водителя';
    $('submitDriver').textContent = driver ? 'Сохранить изменения' : 'Добавить водителя';
    $('cancelDriverEdit').hidden = !driver;
    if (driver) form.elements.name.focus();
}

function renderDrivers() {
    const drivers = available(state.drivers);
    const query = searchText($('driverSearch').value);
    const entries = drivers.filter(d => searchText(d.name).includes(query) &&
        (!$('driverFilterLicense').value || d.licenses.includes($('driverFilterLicense').value)));
    entries.sort((a,b) => compareText(a.name,b.name));
    list('driverList',entries.map(d => {
        const edit = el('button','Изменить','secondary');
        edit.type = 'button';
        edit.onclick = () => editDriver(d);
        return row(driverLabel(d),[
        'Права · ' + d.licenses.join(', '),
        d.passport ? 'Паспорт · ••••' + d.passport.slice(-4) : 'Паспорт ещё не указан',
        state.shifts.some(s => s.driver === d.id && s.status === 'ACTIVE') ? 'На линии' :
            state.shifts.some(s => s.driver === d.id && s.date === today && s.status === 'PLANNED') ? 'Есть назначение сегодня' : 'Свободен от линии'
    ],edit,action('Удалить',{action:'archiveDriver',id:d.id},'remove','Убрать водителя из списка?'));
    }),drivers.length ? 'Водители по этим условиям не найдены.' : 'Добавьте водителя.');
}

function shiftRow(s) {
    const buttons = [];
    if (s.status === 'PLANNED') buttons.push(action('Выпустить',{action:'start',id:s.id}), action('Отменить',{action:'cancel',id:s.id}));
    if (s.status === 'ACTIVE') {
        buttons.push(action('Подтвердить прибытие в депо',{action:'finish',id:s.id}));
        const incident = el('button','Сообщить о ЧП','remove');
        incident.type = 'button';
        incident.onclick = () => {
            location.hash = 'service';
            $('workVehicle').value = s.vehicle;
            $('workType').value = 'incident';
            serviceMode();
        };
        buttons.push(incident);
    }
    return row(driverLabel(driver(s.driver)) + ' · ' + labels[s.status],[
        dateText(s.date) + ' · ' + hoursLabel(s.from,s.until),
        vehicleLabel(vehicle(s.vehicle)),
        s.ended ? 'Фактическое окончание · ' + dateText(s.ended.slice(0,10)) + ' ' + s.ended.slice(11,16) : ''
    ],...buttons);
}

function vehicleRouteOptions() {
    const trolley = kinds[$('kind').value]?.[1] === 'I';
    fill('vehicleRoute',available(state.routes).filter(r => r.trolley === trolley),r => '№ '+r.number,
        'Сначала добавьте маршрут этого типа');
}

function absenceAt(driverId, date) {
    return state.absences.filter(a => a.driver === driverId && a.status === 'APPROVED' && a.from <= date && a.until >= date)
        .sort((a,b) => Number(b.kind === 'SICK') - Number(a.kind === 'SICK'))[0];
}

function vacationDays(driverId, year) {
    return state.absences.filter(a => a.driver === driverId && a.kind === 'VACATION' && a.status === 'APPROVED')
        .reduce((sum,a) => {
            const start = [a.from,year+'-01-01'].sort().at(-1);
            const end = [a.until,year+'-12-31'].sort()[0];
            return start > end ? sum : sum + (Date.parse(end)-Date.parse(start))/86400000 + 1;
        },0);
}

function showAllowance() {
    const sick = $('absenceKind').value === 'recordSick';
    const id = Number($('absenceDriver').value);
    const year = ($('absenceFrom').value || today || '').slice(0,4);
    const minimum = today ? plusDays(today,14) : '';
    $('absenceFrom').min = sick ? '' : minimum;
    $('absenceUntil').min = $('absenceFrom').value;
    $('submitAbsence').textContent = sick ? 'Зарегистрировать больничный' : 'Оформить отпуск';
    $('absenceAllowance').textContent = sick
        ? 'Смены на даты больничного будут отменены. Дни отпуска не расходуются.'
        : id && year ? 'Остаток отпуска за ' + year + ' год — ' + (30-vacationDays(id,year)) + ' из 30 календарных дней.'
        : 'Лимит отпуска — 30 календарных дней в год.';
    if (!sick && minimum) $('absenceAllowance').textContent += ' Ближайшая дата начала — ' + dateText(minimum) +
        '. Назначенные смены на даты отпуска будут сняты.';
    if (sick) $('absenceAllowance').textContent += ' Если водитель сейчас на линии, его смена будет прервана.';
}

function renderAbsences() {
    const status = {REQUESTED:'Старая заявка · отпуск не оформлен', APPROVED:'В графике', REJECTED:'Отклонён', CANCELLED:'Отменён'};
    const rows = state.absences.filter(a => matching('absenceFilterDriver',a.driver) && matching('absenceFilterKind',a.kind))
        .sort((a,b) => b.from.localeCompare(a.from) || b.id - a.id).map(a => {
        const buttons = [];
        const details = [dateText(a.from)+' — '+dateText(a.until), status[a.status]];
        if (a.status === 'REQUESTED')
            buttons.push(action('Отменить заявку',{action:'cancelAbsence',id:a.id},'remove'));
        if (a.status === 'APPROVED' && a.from > today)
            buttons.push(action('Отменить',{action:'cancelAbsence',id:a.id},'remove','Снять отсутствие с графика? Смены автоматически не восстановятся.'));
        if (a.status === 'APPROVED') {
            const showWeek = el('button','Показать в графике','secondary');
            showWeek.type = 'button';
            showWeek.onclick = () => {
                $('viewDate').value = a.from;
                $('weekDriver').value = String(a.driver);
                renderWeek();
                location.hash = 'shifts';
                requestAnimationFrame(() => $('viewDate').scrollIntoView({block:'center'}));
            };
            buttons.push(showWeek);
        }
        return row(driverLabel(driver(a.driver)) + ' · ' + (a.kind === 'SICK' ? 'Больничный' : 'Отпуск'),details,...buttons);
    });
    list('absenceList', rows, state.absences.length ? 'Отсутствия по этим условиям не найдены.' : 'Отпусков и больничных пока нет.');
}

function driverOptions() {
    const selected = vehicle(Number($('shiftVehicle').value));
    const selectedRoute = selected && route(selected.route);
    $('shiftRouteSummary').textContent = selectedRoute ? endpoints(selectedRoute) + ' · ' +
        hoursLabel(selectedRoute.from,selectedRoute.until) : '';
    const form = $('shiftDate').form;
    const start = form.elements.from.value;
    const end = form.elements.until.value;
    const date = $('shiftDate').value;
    const overnight = start && end && end < start;
    $('shiftTimeSummary').textContent = overnight && date ? 'Окончание ' + dateText(plusDays(date,1)) + ' в ' + end :
        'Если конец раньше начала, смена закончится на следующий день.';
    const followingDate = overnight && end !== '00:00' && date ? plusDays(date,1) : date;
    fill('shiftDriver',available(state.drivers).filter(d => selected && d.licenses.includes(kinds[selected.kind][1]) &&
        !absenceAt(d.id,date) && !absenceAt(d.id,followingDate)),driverLabel,'Нет доступных водителей с нужными правами');
}

function plusDays(date, n) {
    const value = new Date(date + 'T00:00:00Z');
    value.setUTCDate(value.getUTCDate() + n);
    return value.toISOString().slice(0,10);
}
function minuteOfDay(t) { return Number(t.slice(0,2))*60 + Number(t.slice(3,5)); }

function shiftBounds(shift) {
    const endDate = time(shift.until) < time(shift.from) ? plusDays(shift.date,1) : shift.date;
    return {
        start: shift.started?.slice(0,16) || shift.date + 'T' + time(shift.from),
        end: shift.ended?.slice(0,16) || endDate + 'T' + time(shift.until)
    };
}

function timetableTable(headers, rows) {
    const table = el('table');
    const head = table.createTHead().insertRow();
    for (const header of headers) head.append(el('th',header));
    const body = table.createTBody();
    for (const values of rows) {
        const line = body.insertRow();
        for (const value of values) {
            const cell = line.insertCell();
            if (value instanceof Node) cell.append(value);
            else cell.textContent = value;
        }
    }
    return table;
}

function buildRuns(route, date, departure, cutoff, shiftId) {
    const terminal = route.stops.length - 1;
    const ring = route.stops[0] === route.stops[terminal];
    const travel = route.stops.slice(1).map((_,i) => route.segmentMinutes[i] ?? route.defaultTravelMinutes);
    const matchesRun = entry => entry.route === route.id && entry.date === date && entry.shift === shiftId;
    const legacy = new Map(state.terminalDwells.filter(matchesRun).map(d => [d.visit * terminal,d.minutes]));
    const adjustments = new Map(state.stopAdjustments.filter(matchesRun).map(d => [d.visit,d]));

    function makeStop(stop, arrival, visit, direction) {
        const adjustment = adjustments.get(visit);
        const firstTerminal = stop === 0 || ring && stop === terminal;
        const defaultDwell = visit === 0 ? 0 : firstTerminal ? route.firstDwell : stop === terminal ? route.lastDwell : 1;
        const custom = adjustment?.dwellMinutes ?? legacy.get(visit);
        const next = ring && stop === terminal ? 1 : stop + direction;
        const defaultTravel = travel[ring && stop === terminal ? 0 : Math.min(stop,next)];
        const customTravel = adjustment?.travelMinutes;
        return {stop,arrival,visit,shiftId,next,defaultDwell,defaultTravel,custom,customTravel,
            dwell:custom ?? defaultDwell, travel:customTravel ?? defaultTravel, departure:null};
    }

    const rows = [];
    let terminalStop = makeStop(0,departure,0,1);
    let direction = 1;
    let lastReady;
    while (true) {
        const begin = terminalStop.arrival + terminalStop.dwell;
        const end = direction === 1 ? terminal : 0;
        const leg = [];
        let previous = terminalStop;
        let clock = begin;
        for (let stop = (ring && previous.stop === terminal ? 0 : previous.stop) + direction;
            direction === 1 ? stop <= end : stop >= end; stop += direction) {
            clock += previous.travel;
            const nextDirection = stop === end && !ring ? -direction : direction;
            const current = makeStop(stop,clock,previous.visit+1,nextDirection);
            leg.push(current);
            previous = current;
            if (stop !== end) {
                clock += current.dwell;
                current.departure = clock;
            }
        }
        if (clock > cutoff) break;

        terminalStop.departure = begin;
        if (!rows.length) rows.push(terminalStop);
        else if (ring) rows.push({...terminalStop,stop:0,arrival:null,visit:null,dwell:null});
        rows.push(...leg);
        terminalStop = previous;
        lastReady = terminalStop.arrival + terminalStop.dwell;
        if (!ring) direction *= -1;
    }
    if (rows[0] && !rows[0].dwell) rows[0] = {...rows[0],arrival:null,dwell:null};
    return {rows,lastReady};
}

function editTerminalVisit(route, date, row) {
    selectedTerminalVisit = {id:route.id,date,shift:row.shiftId,visit:row.visit};
    const when = row.arrival === null ? 'отправление ' + formatArrival(row.departure) : 'прибытие ' + formatArrival(row.arrival);
    $('terminalDwellLabel').textContent = route.stops[row.stop] + ' · ' + when +
        ' · ' + (row.shiftId ? '№ ' + vehicle(state.shifts.find(s => s.id === row.shiftId).vehicle).number : 'расчётный автобус');
    $('terminalDwellMinutes').value = row.custom ?? '';
    $('terminalDwellMinutes').placeholder = row.defaultDwell ? String(row.defaultDwell) : 'Без стоянки';
    $('stopTravelLabel').textContent = 'До остановки «' + route.stops[row.next] + '», минут';
    $('stopTravelMinutes').value = row.customTravel ?? '';
    $('stopTravelMinutes').placeholder = String(row.defaultTravel);
    $('resetTerminalDwell').hidden = row.custom == null && row.customTravel == null;
    $('terminalDwellForm').hidden = false;
    $('terminalDwellMinutes').focus();
}

function closeTerminalVisit() {
    selectedTerminalVisit = undefined;
    $('terminalDwellForm').hidden = true;
}

async function saveTerminalVisit(dwellMinutes, travelMinutes) {
    if (!selectedTerminalVisit) return;
    if (await save({action:'stopAdjustment',...selectedTerminalVisit,dwellMinutes,travelMinutes})) closeTerminalVisit();
}

function terminalEditButton(route,date,row) {
    const button = el('button','Изменить разово','secondary');
    button.type = 'button';
    button.setAttribute('aria-label','Изменить разово · ' + route.stops[row.stop] + ' · ' + formatArrival(row.arrival ?? row.departure));
    button.onclick = () => editTerminalVisit(route,date,row);
    return button;
}

function renderSavedStopAdjustments(route, date, rows) {
    const entries = state.stopAdjustments.filter(change => change.route === route.id && change.date === date);
    $('savedStops').hidden = !entries.length;
    const items = entries.map(change => {
        const stop = rows.find(row => row.shiftId === change.shift && row.visit === change.visit);
        const shift = state.shifts.find(s => s.id === change.shift);
        const title = shift ? 'Машина № ' + vehicle(shift.vehicle).number : 'Расчётный автобус';
        const detail = stop ? route.stops[stop.stop] + ' · ' + formatArrival(stop.arrival ?? stop.departure) :
            'Посещение № ' + (change.visit + 1) + ' сейчас вне расписания';
        const minutes = [change.dwellMinutes == null ? '' : 'Стоянка · ' + change.dwellMinutes + ' мин',
            change.travelMinutes == null ? '' : 'Проезд · ' + change.travelMinutes + ' мин'].filter(Boolean).join(' · ');
        return row(title,[detail,minutes],action('Сбросить изменение',{action:'stopAdjustment',id:route.id,date,
            shift:change.shift,visit:change.visit}));
    });
    list('savedStopRows',items,'Разовых изменений нет.');
}

function renderTimetable(resetStop = false) {
    $('savedStops').hidden = true;
    const route = state.routes.find(r => String(r.id) === $('timetableRoute').value);
    const date = $('timetableDate').value;
    if (resetStop) $('timetableStop').replaceChildren();
    fill('timetableStop',route ? [{id:-1,name:'Все остановки'},...route.stops.map((name,id) => ({id,name}))] : [],
        stop => stop.id === -1 ? stop.name : (stop.id + 1) + '. ' + stop.name,'Сначала выберите маршрут');
    $('timetableRouteHint').textContent = route
        ? 'Расчётное время · ' + hoursLabel(route.from,route.until) + ' · до депо ' + route.depotMinutes + ' мин'
        : '';
    if (!route || !date) {
        list('arrivalRows',[],'Выберите маршрут и дату.');
        list('depotRows',[],'Выберите маршрут и дату.');
        return;
    }
    const weekday = new Date(date+'T00:00Z').getUTCDay() || 7;
    if (!route.days.includes(weekday)) {
        list('arrivalRows',[],'В этот день маршрут не работает.');
        list('depotRows',[],'В этот день маршрут не работает.');
        return;
    }

    const first = minuteOfDay(route.from);
    const last = minuteOfDay(route.until) + (time(route.until) < time(route.from) ? 1440 : 0);
    const midnight = Date.parse(date+'T00:00Z');
    const minute = timestamp => (Date.parse(timestamp+'Z') - midnight) / 60000;
    const assignments = state.shifts.filter(s => vehicle(s.vehicle).route === route.id &&
        ['PLANNED','ACTIVE','DONE'].includes(s.status)).map(s => {
        const start = minute(s.date+'T'+time(s.from));
        const end = minute(s.date+'T'+time(s.until)) + (time(s.until) < time(s.from) ? 1440 : 0);
        return {shift:s,start,end,leaveForDepot:end-route.depotMinutes};
    }).filter(a => a.start >= first && a.end <= last)
        .sort((a,b) => a.leaveForDepot-b.leaveForDepot || a.start-b.start);

    const stopIndex = Number($('timetableStop').value);
    const rows = [];
    const depot = [];
    let nextFirstDeparture = first;
    assignments.sort((a,b) => a.start-b.start || a.shift.id-b.shift.id);
    for (const {shift,start,end,leaveForDepot} of assignments) {
        const departure = Math.max(start,nextFirstDeparture);
        const run = buildRuns(route,date,departure,leaveForDepot,shift.id);
        rows.push(...run.rows);
        if (run.rows.length) nextFirstDeparture = departure + route.interval;
        const depotDeparture = Math.max(leaveForDepot,run.lastReady ?? start);
        const depotArrival = depotDeparture + route.depotMinutes;
        depot.push([
            '№ ' + vehicle(shift.vehicle).number,
            driverLabel(driver(shift.driver)),
            formatArrival(depotDeparture),
            formatArrival(depotArrival) + (depotArrival > end ? ' · позже конца смены' : ''),
            shift.ended ? formatArrival(minute(shift.ended.slice(0,16))) : '—'
        ]);
    }
    if (!assignments.length) {
        rows.push(...buildRuns(route,date,first,last,0).rows);
        $('timetableRouteHint').textContent += ' · Пример для одного автобуса. Назначенных смен нет.';
    }
    renderSavedStopAdjustments(route,date,rows);
    const shown = rows.filter(r => stopIndex === -1 || r.stop === stopIndex)
        .sort((a,b) => (a.arrival ?? a.departure) - (b.arrival ?? b.departure));
    const arrivals = shown.map(row => [
        route.stops[row.stop],
        row.arrival === null ? '—' : formatArrival(row.arrival),
        row.dwell == null ? '—' : row.dwell + ' мин' + (row.custom !== undefined ? ' · разово' : ''),
        row.departure === null ? '—' : formatArrival(row.departure),
        row.customTravel == null ? '—' : row.customTravel + ' мин · разово',
        row.shiftId ? '№ ' + vehicle(state.shifts.find(s => s.id === row.shiftId).vehicle).number : 'Расчётный автобус',
        row.visit !== null ? terminalEditButton(route,date,row) : ''
    ]);
    list('arrivalRows',arrivals.length ? [timetableTable(['Остановка','Прибытие','Стоянка','Отправление','Изменение проезда','Машина','Действие'],arrivals)] : [],
        'Нет прибытий по выбранным условиям.');
    list('depotRows',depot.length ? [timetableTable(['Машина','Водитель','Выезд в депо','Прибытие по плану','Прибытие по факту'],depot)] : [],
        'На эту дату нет смен для маршрута.');
}

function shiftPart(shift, date) {
    const {start,end} = shiftBounds(shift);
    const dayStart = date + 'T00:00';
    const dayEnd = plusDays(date,1) + 'T00:00';
    const from = start > dayStart ? start : dayStart;
    const until = end < dayEnd ? end : dayEnd;
    if (until <= from) return null;
    return {from:from.slice(11), until:until === dayEnd ? '24:00' : until.slice(11)};
}

function renderWeek() {
    const date = $('viewDate').value || today;
    const monday = plusDays(date,-((new Date(date + 'T00:00:00Z').getUTCDay()+6)%7));
    const dates = days.map((_,i) => plusDays(monday,i));
    const weekShifts = state.shifts.filter(s => matching('weekDriver',s.driver) && (dates.includes(s.date) || dates.some(date => shiftPart(s,date))))
        .sort((a,b) => (a.date+a.from).localeCompare(b.date+b.from));
    const activeDrivers = state.drivers.filter(d => matching('weekDriver',d.id) && (!d.archived ||
        weekShifts.some(s => s.driver === d.id) || state.absences.some(a => a.driver === d.id && a.status === 'APPROVED' &&
            a.from <= dates[6] && a.until >= dates[0])));
    activeDrivers.sort((a,b) => compareText(a.name,b.name));
    const table = el('table');
    const heading = table.createTHead().insertRow();
    for (const [i,label] of ['Водитель',...days].entries()) heading.append(el('th',i ? label + ' ' + dates[i-1].slice(8) : label));
    for (const d of activeDrivers) {
        const line = table.createTBody().insertRow();
        const shifts = weekShifts.filter(s => s.driver === d.id && s.status !== 'CANCELLED');
        const minutes = dates.reduce((sum,date) => sum + shifts.reduce((daily,shift) => {
            const part = shiftPart(shift,date);
            return daily + (part ? minuteOfDay(part.until) - minuteOfDay(part.from) : 0);
        },0),0);
        const name = el('th',driverLabel(d));
        name.append(el('small',Math.floor(minutes/60) + ' ч ' + minutes%60 + ' мин'));
        line.append(name);
        for (const day of dates) {
            const cell = line.insertCell();
            const daily = shifts.map(s => ({s,part:shiftPart(s,day)})).filter(entry => entry.part);
            const absence = absenceAt(d.id,day);
            if (absence) cell.append(el('strong',absence.kind === 'SICK' ? 'Больничный' : 'Отпуск'));
            else if (!daily.length) cell.append(el('span','Выходной','off'));
            for (const {s,part} of daily) {
                cell.append(el('span',part.from+'–'+part.until),el('small','№ '+route(vehicle(s.vehicle).route).number+' · '+labels[s.status]));
            }
        }
    }
    list('week',activeDrivers.length ? [table] : [],state.drivers.length ? 'В этой неделе нет записей для выбранного водителя.' : 'График появится после добавления водителей.');
    const assignments = weekShifts.filter(s => matching('shiftFilterRoute',vehicle(s.vehicle).route) &&
        matching('shiftFilterStatus',s.status));
    list('shiftList',assignments.map(shiftRow),weekShifts.length ? 'Назначения по этим условиям не найдены.' : 'Назначений на эту неделю пока нет.');
}

function renderFleet() {
    const vehicles = available(state.vehicles);
    const entries = vehicles.filter(v => matching('fleetFilterRoute',v.route) &&
        matching('fleetFilterKind',v.kind) && matching('fleetFilterStatus',vehicleStatus(v)));
    entries.sort((a,b) => ($('fleetSort').value === 'service' ? a.serviceDue.localeCompare(b.serviceDue) : 0)
        || compareText(a.number,b.number));
    const rows = entries.map(v => row(vehicleLabel(v),[vehicleStatus(v),'ТО · '+dateText(v.serviceDue)],
        action('Удалить',{action:'archiveVehicle',id:v.id},'remove','Убрать транспорт из парка?')));
    list('vehicleList',rows,vehicles.length ? 'Транспорт по этим условиям не найден.' : 'Добавьте транспорт.');
}

function renderEvents() {
    const entries = state.events.filter(e => matching('eventFilterVehicle',e.vehicle) && matching('eventFilterAction',e.action));
    entries.reverse();
    entries.sort((a,b) => b.time.localeCompare(a.time));
    const rows = entries.map(e => row(labels[e.action]+' · № '+vehicle(e.vehicle).number,
        [dateText(e.time.slice(0,10))+' '+e.time.slice(11,16),e.note]));
    list('events',rows,state.events.length ? 'События по этим условиям не найдены.' : 'Записей пока нет.');
}

function refreshFilterOptions() {
    const drivers = [...state.drivers].sort((a,b) => compareText(a.name,b.name));
    const driverName = d => driverLabel(d) + (d.archived ? ' · архив' : '');
    fillFilter('weekDriver',drivers,driverName,'Все водители');
    fillFilter('absenceFilterDriver',drivers,driverName,'Все водители');
    const routes = [...state.routes].sort((a,b) => compareText(a.number,b.number));
    const routeName = r => '№ ' + r.number + (r.archived ? ' · архив' : '');
    fillFilter('fleetFilterRoute',available(routes),routeName,'Все маршруты');
    fillFilter('shiftFilterRoute',routes,routeName,'Все маршруты');
    fillFilter('eventFilterVehicle',[...state.vehicles].sort((a,b) => compareText(a.number,b.number)),
        v => vehicleLabel(v) + (v.archived ? ' · архив' : ''),'Все машины');
    const eventTypes = ['incident','sickShift','recover','inspect','service'];
    fillFilter('eventFilterAction',eventTypes.map(id => ({id})),item => labels[item.id],'Все события');
}

function render() {
    const vehicles = available(state.vehicles);
    $('today').textContent = dateText(today) + ' · Минское время';
    $('shiftDate').min = today;
    if (!$('shiftDate').value) $('shiftDate').value = today;
    if (!$('viewDate').value) $('viewDate').value = today;
    vehicleRouteOptions();
    fill('shiftVehicle',vehicles,vehicleLabel);
    fill('workVehicle',vehicles,vehicleLabel);
    driverOptions();
    refreshFilterOptions();
    fill('absenceDriver',available(state.drivers),driverLabel,'Сначала добавьте водителя');
    showAllowance();
    const timetableRoutes = available(state.routes).sort((a,b) => compareText(a.number,b.number));
    const previousTimetableRoute = $('timetableRoute').value;
    fill('timetableRoute',timetableRoutes,r => '№ '+r.number,'Сначала добавьте маршрут');
    if (!$('timetableDate').value) $('timetableDate').value = today;
    renderTimetable(previousTimetableRoute !== $('timetableRoute').value);
    renderRoutes();
    renderDrivers();
    renderAbsences();
    renderWeek();
    renderFleet();
    renderEvents();
    const active = state.shifts.filter(s => s.status === 'ACTIVE');
    const issues = vehicles.filter(v => !['На линии','Готов к выпуску'].includes(vehicleStatus(v)));
    $('metrics').replaceChildren(...[[active.length,'На линии'],[vehicles.length,'Транспорт в парке'],[issues.length,'Требуют внимания']]
        .map(([n,label]) => { const m = el('div',null,'metric'); m.append(el('strong',String(n)),el('span',label)); return m; }));
    list('onLine',active.map(shiftRow),'Сейчас на линии никого. Выпустите машину из графика.');
    list('attention',issues.map(v => row(vehicleLabel(v),[vehicleStatus(v)])),'Транспорт готов к работе.');
}

async function refresh() {
    try {
        const data = await request('/api/city');
        state = data.state;
        today = data.now.slice(0,10);
        render();
    } catch (e) { notice(e.message,true); }
}

async function save(command) {
    try {
        state = await request('/api/city',command);
        if (command.action === 'shift') $('viewDate').value = command.date;
        if (command.action === 'recordVacation' || command.action === 'recordSick') $('viewDate').value = command.date;
        render();
        notice('Сохранено');
        return true;
    } catch (e) { notice(e.message,true); return false; }
}

function serviceMode() {
    const needsDate = $('workType').value === 'service';
    $('nextService').hidden = !needsDate;
    $('nextService').querySelector('input').required = needsDate;
}

for (const [id,label] of Object.entries(kinds)) $('kind').add(new Option(label.join(' · '),id));
days.forEach((day,i) => {
    const label = el('label');
    const input = el('input');
    Object.assign(input,{type:'checkbox',name:'days',value:i+1,checked:i<5});
    label.append(input,' '+day);
    $('routeDays').append(label);
});

for (const form of document.querySelectorAll('form[data-action]')) {
    form.onsubmit = async event => {
        event.preventDefault();
        const data = new FormData(form);
        const command = Object.fromEntries(data);
        command.action = form.dataset.action;
        if (command.action === 'maintenance') { command.action = command.work; delete command.work; }
        if (command.action === 'absence') {
            command.action = command.kind;
            delete command.kind;
            if (command.action === 'recordVacation' && command.date < plusDays(today,14)) {
                notice('Отпуск можно начать с ' + dateText(plusDays(today,14)),true);
                return;
            }
        }
        if (command.action === 'driver' || command.action === 'editDriver') command.licenses = data.getAll('licenses');
        if (command.action === 'route' || command.action === 'editRoute') {
            command.stops = command.stops.split(/\r?\n/).map(x => x.trim()).filter(Boolean);
            command.days = data.getAll('days').map(Number);
        }
        if (command.action === 'shift') command.repeat = data.has('repeat');
        if (!command.date) delete command.date;
        for (const field of ['route','id','vehicle','driver','interval','defaultTravelMinutes','depotMinutes','firstDwell','lastDwell'])
            if (field in command) command[field] = Number(command[field]);
        const button = form.querySelector('button');
        button.disabled = true;
        try {
            if (await save(command)) {
                if (command.action === 'vehicle') form.elements.number.value = '';
                if (command.action === 'route' || command.action === 'editRoute') editRoute(null);
                if (command.action === 'driver' || command.action === 'editDriver') editDriver(null);
                if ('note' in command) form.elements.note.value = '';
            }
        } finally { button.disabled = false; }
    };
}

$('timetableRoute').onchange = () => { closeTerminalVisit(); if (state) renderTimetable(true); };
for (const id of ['timetableDate','timetableStop']) $(id).onchange = () => { closeTerminalVisit(); if (state) renderTimetable(); };
$('cancelRouteEdit').onclick = () => editRoute(null);
$('closeTerminalDwell').onclick = closeTerminalVisit;
$('resetTerminalDwell').onclick = () => saveTerminalVisit(null,null);
$('terminalDwellForm').onsubmit = async event => {
    event.preventDefault();
    const minutes = id => $(id).value === '' ? null : Number($(id).value);
    await saveTerminalVisit(minutes('terminalDwellMinutes'),minutes('stopTravelMinutes'));
};
$('kind').onchange = vehicleRouteOptions;
$('shiftVehicle').onchange = driverOptions;
$('workType').onchange = serviceMode;
fillFilter('fleetFilterKind',Object.keys(kinds).map(id => ({id})),item => kinds[item.id][0],'Все типы');
const filterBindings = [
    [renderRoutes,['routeSearch','routeFilterKind','routeSort']],
    [renderFleet,['fleetFilterRoute','fleetFilterKind','fleetFilterStatus','fleetSort']],
    [renderDrivers,['driverSearch','driverFilterLicense']],
    [renderWeek,['viewDate','weekDriver','shiftFilterRoute','shiftFilterStatus']],
    [renderAbsences,['absenceFilterDriver','absenceFilterKind']],
    [renderEvents,['eventFilterVehicle','eventFilterAction']]
];
for (const [redraw, controls] of filterBindings) {
    for (const id of controls) $(id).addEventListener('input',() => { if (state) redraw(); });
}
$('shiftDate').onchange = driverOptions;
for (const name of ['from','until']) $('shiftDate').form.elements[name].oninput = driverOptions;
$('cancelDriverEdit').onclick = () => editDriver(null);
$('absenceDriver').onchange = showAllowance;
$('absenceKind').onchange = showAllowance;
$('absenceFrom').onchange = showAllowance;
$('refresh').onclick = refresh;
$('logout').onclick = () => request('/logout',{}).catch(e => notice(e.message,true));
addEventListener('hashchange',navigate);
navigate();
refresh();
