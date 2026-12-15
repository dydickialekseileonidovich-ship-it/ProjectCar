'use strict';

const $ = id => document.getElementById(id);
const sections = {overview:'Обзор смены', routes:'Маршруты', fleet:'Транспорт', drivers:'Водители',
    shifts:'График работы', absences:'Отпуск и больничные', service:'ТО и происшествия'};
const kinds = {
    BUS:['Обычный автобус','D'], ARTICULATED:['Автобус-гармошка','DE'],
    TROLLEY:['Троллейбус','I'], ELECTRIC:['Электробус','D'],
    ARTICULATED_ELECTRIC:['Сочленённый электробус','DE'], ARTICULATED_TROLLEY:['Сочленённый троллейбус','I']
};
const labels = {PLANNED:'Запланирована', ACTIVE:'На линии', DONE:'Завершена', INTERRUPTED:'Прервана', CANCELLED:'Отменена',
    incident:'ЧП на линии', recover:'Причина устранена', inspect:'Осмотр пройден', service:'ТО завершено'};
const days = ['Пн','Вт','Ср','Чт','Пт','Сб','Вс'];
let state;
let today;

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
        arrival += custom ?? route.defaultTravelMinutes;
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

function renderRoutes() {
    const open = new Set([...$('routeList').querySelectorAll('details[open]')].map(node => Number(node.dataset.route)));
    const routes = available(state.routes).map(r => {
        const item = el('article');
        item.append(row('Маршрут ' + r.number,[
            r.trolley ? 'Троллейбусный' : 'Автобусный',
            [...r.days].sort().map(d => days[d-1]).join(', ') + ' · ' + time(r.from) + '–' + time(r.until) + ' · отправления каждые ' + r.interval + ' мин',
            r.stops.join(' → ')
        ],action('Удалить',{action:'archiveRoute',id:r.id},'remove','Убрать маршрут из списка?')));
        item.append(routeTravel(r,open.has(r.id)));
        return item;
    });
    list('routeList',routes,'Добавьте маршрут с остановками.');
}

function renderDrivers() {
    list('driverList',available(state.drivers).map(d => row(d.name,[
        'Права · ' + d.licenses.join(', '),
        state.shifts.some(s => s.driver === d.id && s.status === 'ACTIVE') ? 'На линии' :
            state.shifts.some(s => s.driver === d.id && s.date === today && s.status === 'PLANNED') ? 'Есть назначение сегодня' : 'Свободен от линии'
    ],action('Удалить',{action:'archiveDriver',id:d.id},'remove','Убрать водителя из списка?'))),'Добавьте водителя.');
}

function shiftRow(s) {
    const buttons = [];
    if (s.status === 'PLANNED') buttons.push(action('Выпустить',{action:'start',id:s.id}), action('Отменить',{action:'cancel',id:s.id}));
    if (s.status === 'ACTIVE') {
        buttons.push(action('Завершить смену',{action:'finish',id:s.id}));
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
    return row(driver(s.driver).name + ' · ' + labels[s.status],[
        dateText(s.date) + ' · ' + time(s.from) + '–' + time(s.until),
        vehicleLabel(vehicle(s.vehicle)),
        s.ended ? 'Фактическое окончание · ' + s.ended.slice(11,16) : ''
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
    if (!sick && minimum) $('absenceAllowance').textContent += ' Ближайшая дата начала — ' + dateText(minimum) + '.';
}

function renderAbsences() {
    fill('absenceDriver',available(state.drivers),d => d.name,'Сначала добавьте водителя');
    showAllowance();
    const status = {REQUESTED:'Ждёт решения', APPROVED:'Подтверждён', REJECTED:'Отклонён', CANCELLED:'Отменён'};
    const rows = [...state.absences].reverse().map(a => {
        const buttons = [];
        const details = [dateText(a.from)+' — '+dateText(a.until), status[a.status]];
        if (a.status === 'REQUESTED') {
            const minimum = plusDays(a.requestedOn || today,14);
            const overlapping = state.shifts.filter(s => s.driver === a.driver && s.status === 'PLANNED' &&
                s.date >= today && s.date >= a.from && s.date <= a.until);
            if (a.from >= today && a.from >= minimum && !driver(a.driver).archived) {
                if (overlapping.length) {
                    const dates = [...new Set(overlapping.map(s => s.date))].sort().map(dateText).join(', ');
                    buttons.push(action('Одобрить и снять смены',{action:'approveVacation',id:a.id,cancelOverlappingShifts:true},
                        'secondary','Одобрить отпуск и отменить смены на эти даты? '+dates));
                } else buttons.push(action('Одобрить',{action:'approveVacation',id:a.id}));
            } else if (a.from < minimum) {
                details.push('Начало слишком близко. Для нового отпуска выберите дату с ' + dateText(plusDays(today,14)) + '.');
            }
            buttons.push(action('Отклонить',{action:'rejectVacation',id:a.id}));
        }
        if (a.status === 'APPROVED' && a.from > today)
            buttons.push(action('Отменить',{action:'cancelAbsence',id:a.id},'remove','Снять отсутствие с графика? Смены автоматически не восстановятся.'));
        if (a.status === 'REQUESTED' || a.status === 'APPROVED') {
            const showWeek = el('button','Показать в графике','secondary');
            showWeek.type = 'button';
            showWeek.onclick = () => {
                $('viewDate').value = a.from;
                renderWeek();
                location.hash = 'shifts';
                requestAnimationFrame(() => $('viewDate').scrollIntoView({block:'center'}));
            };
            buttons.push(showWeek);
        }
        return row(driver(a.driver).name + ' · ' + (a.kind === 'SICK' ? 'Больничный' : 'Отпуск'),details,...buttons);
    });
    list('absenceList', rows, 'Запросов и больничных пока нет.');
}

function driverOptions() {
    const selected = vehicle(Number($('shiftVehicle').value));
    fill('shiftDriver',available(state.drivers).filter(d => selected && d.licenses.includes(kinds[selected.kind][1]) && !absenceAt(d.id,$('shiftDate').value)),
        d => d.name,'Нет доступных водителей с нужными правами');
}

function plusDays(date, n) {
    const value = new Date(date + 'T00:00:00Z');
    value.setUTCDate(value.getUTCDate() + n);
    return value.toISOString().slice(0,10);
}
function minuteOfDay(t) { return Number(t.slice(0,2))*60 + Number(t.slice(3,5)); }

function renderWeek() {
    const date = $('viewDate').value || today;
    const monday = plusDays(date,-((new Date(date + 'T00:00:00Z').getUTCDay()+6)%7));
    const dates = days.map((_,i) => plusDays(monday,i));
    const activeDrivers = available(state.drivers);
    const weekShifts = state.shifts.filter(s => dates.includes(s.date)).sort((a,b) => (a.date+a.from).localeCompare(b.date+b.from));
    const table = el('table');
    const heading = table.createTHead().insertRow();
    for (const [i,label] of ['Водитель',...days].entries()) heading.append(el('th',i ? label + ' ' + dates[i-1].slice(8) : label));
    for (const d of activeDrivers) {
        const line = table.createTBody().insertRow();
        const shifts = weekShifts.filter(s => s.driver === d.id && s.status !== 'CANCELLED');
        const minutes = shifts.reduce((sum,s) => sum + Math.max(0,minuteOfDay(s.ended?.slice(11) || s.until)
            - minuteOfDay(s.started?.slice(11) || s.from)),0);
        const name = el('th',d.name);
        name.append(el('small',Math.floor(minutes/60) + ' ч ' + minutes%60 + ' мин'));
        line.append(name);
        for (const day of dates) {
            const cell = line.insertCell();
            const daily = shifts.filter(s => s.date === day);
            const absence = absenceAt(d.id,day);
            if (absence) cell.append(el('strong',absence.kind === 'SICK' ? 'Больничный' : 'Отпуск'));
            else {
                const pending = state.absences.find(a => a.driver === d.id && a.status === 'REQUESTED' &&
                    day >= a.from && day <= a.until);
                if (pending) cell.append(el('small','Отпуск · ждёт решения','warning'));
                else if (!daily.length) cell.append(el('span','Выходной','off'));
            }
            for (const s of daily) {
                cell.append(el('span',time(s.from)+'–'+time(s.until)),el('small','№ '+route(vehicle(s.vehicle).route).number+' · '+labels[s.status]));
            }
        }
    }
    list('week',activeDrivers.length ? [table] : [],'График появится после добавления водителей.');
    list('shiftList',weekShifts.map(shiftRow),'Назначений на эту неделю пока нет.');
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
    renderRoutes();
    renderDrivers();
    renderAbsences();
    renderWeek();
    list('vehicleList',vehicles.map(v => row(vehicleLabel(v),[vehicleStatus(v),'ТО · '+dateText(v.serviceDue)], 
        action('Удалить',{action:'archiveVehicle',id:v.id},'remove','Убрать транспорт из парка?'))),'Добавьте транспорт.');
    list('events',[...state.events].reverse().map(e => row(labels[e.action]+' · № '+vehicle(e.vehicle).number,
        [dateText(e.time.slice(0,10))+' '+e.time.slice(11,16),e.note])),'Записей пока нет.');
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
        if (command.action === 'approveVacation') {
            $('viewDate').value = state.absences.find(a => a.id === command.id).from;
        }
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
            if (command.action === 'requestVacation' && command.date < plusDays(today,14)) {
                notice('Отпуск можно начать с ' + dateText(plusDays(today,14)),true);
                return;
            }
            if (command.action === 'recordSick' && !confirm('Зарегистрировать больничный и снять назначения на эти даты?')) return;
        }
        if (command.action === 'driver') command.licenses = data.getAll('licenses');
        if (command.action === 'route') {
            command.stops = command.stops.split(/\r?\n/).map(x => x.trim()).filter(Boolean);
            command.days = data.getAll('days').map(Number);
        }
        if (command.action === 'shift') command.repeat = data.has('repeat');
        if (!command.date) delete command.date;
        for (const field of ['route','id','vehicle','driver','interval','defaultTravelMinutes'])
            if (field in command) command[field] = Number(command[field]);
        const button = form.querySelector('button');
        button.disabled = true;
        try {
            if (await save(command)) {
                if (command.action === 'vehicle' || command.action === 'route') form.elements.number.value = '';
                if (command.action === 'driver') form.elements.name.value = '';
                if ('note' in command) form.elements.note.value = '';
            }
        } finally { button.disabled = false; }
    };
}

$('kind').onchange = vehicleRouteOptions;
$('shiftVehicle').onchange = driverOptions;
$('workType').onchange = serviceMode;
$('viewDate').onchange = renderWeek;
$('shiftDate').onchange = driverOptions;
$('absenceDriver').onchange = showAllowance;
$('absenceKind').onchange = showAllowance;
$('absenceFrom').onchange = showAllowance;
$('refresh').onclick = refresh;
$('logout').onclick = () => request('/logout',{}).catch(e => notice(e.message,true));
addEventListener('hashchange',navigate);
navigate();
refresh();
