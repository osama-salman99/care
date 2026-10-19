// iOS Safari only applies :active (the pressed look) once some touch listener exists.
document.addEventListener('touchstart', function () {}, { passive: true });
(function () {
  'use strict';

  var TABS = [
    { id: 'today', name: 'Today' },
    { id: 'plan', name: 'Plan' },
    { id: 'products', name: 'Products' },
    { id: 'checkin', name: 'Check-in' },
    { id: 'notes', name: 'Notes' }
  ];
  var DAY_NAMES = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
  var LONG_DAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
  var MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

  var csrf = null;
  var data = null;
  // What the page shows, kept across redraws: the section, the chosen day, the opened cards,
  // the phase shown on the Plan, and which products just went to Cart.
  var tab = tabFromHash();
  var chosen = null;
  var open = {};
  var planPhase = null;
  var carted = {};

  var $ = function (id) { return document.getElementById(id); };

  // ── talking to the server ──

  function csrfToken(force) {
    if (csrf && !force) { return Promise.resolve(csrf); }
    return fetch('/api/csrf', { credentials: 'same-origin' })
      .then(function (r) { return r.ok ? r.json() : Promise.reject(new Error('Signed out? Reload the page.')); })
      .then(function (token) { csrf = token; return token; });
  }

  // Every change answers with everything; the page redraws from it.
  function send(method, path, body, retry) {
    return csrfToken(retry).then(function (token) {
      var headers = { 'Content-Type': 'application/json' };
      headers[token.headerName] = token.token;
      return fetch(path, { method: method, credentials: 'same-origin', headers: headers, body: JSON.stringify(body) });
    }).then(function (r) {
      if (r.status === 403 && !retry) { return send(method, path, body, true); }
      if (!r.ok) {
        return r.json().catch(function () { return {}; }).then(function (e) {
          throw new Error(e.message || 'That did not save (' + r.status + ').');
        });
      }
      return r.json();
    }).then(function (answer) {
      problem(null);
      if (answer.routine) { take(answer); render(); }
      return answer;
    }).catch(function (e) { problem(e.message); return null; });
  }

  function load() {
    return fetch('/api/care', { credentials: 'same-origin', cache: 'no-store' })
      .then(function (r) { return r.ok ? r.json() : Promise.reject(new Error('Could not load the routine (' + r.status + ').')); })
      .then(function (answer) { problem(null); take(answer); render(); })
      .catch(function (e) { problem(e.message); });
  }

  function take(answer) {
    var newDay = !data || data.today !== answer.today;
    data = answer;
    data.dayMap = {};
    data.days.forEach(function (d) { data.dayMap[d.date] = d; });
    data.done = {};
    data.ticks.forEach(function (t) { data.done[t.date + '|' + t.step] = true; });
    data.steps = {};
    data.routine.steps.forEach(function (s) { data.steps[s.id] = s; });
    data.areas = {};
    data.routine.areas.forEach(function (a) { data.areas[a.id] = a; });
    data.products = {};
    data.routine.products.forEach(function (p) { data.products[p.id] = p; });
    // A page left open overnight moves on to the new day by itself.
    if (newDay || !chosen) { chosen = data.today; }
  }

  function problem(text) {
    var box = $('problem');
    box.hidden = !text;
    box.textContent = text || '';
    $('field').classList.toggle('fail', !!text);
  }

  // ── dates ──

  function parse(s) { var p = s.split('-'); return new Date(Date.UTC(+p[0], +p[1] - 1, +p[2])); }
  function iso(d) { return d.toISOString().slice(0, 10); }
  function addDays(s, n) { var d = parse(s); d.setUTCDate(d.getUTCDate() + n); return iso(d); }
  function weekday(s) { return (parse(s).getUTCDay() + 6) % 7; }   // 0 = Monday
  function monday(s) { return addDays(s, -weekday(s)); }
  function short(s) { var d = parse(s); return DAY_NAMES[weekday(s)] + ' ' + d.getUTCDate() + ' ' + MONTHS[d.getUTCMonth()]; }
  function dayMonth(s) { var d = parse(s); return d.getUTCDate() + ' ' + MONTHS[d.getUTCMonth()]; }

  // ── helpers ──

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) { e.className = cls; }
    if (text !== undefined && text !== null) { e.textContent = text; }
    return e;
  }

  function button(cls, text, title, onClick) {
    var b = el('button', cls, text);
    b.type = 'button';
    if (title) { b.title = title; b.setAttribute('aria-label', title); }
    b.addEventListener('click', onClick);
    return b;
  }

  function areaClass(areaId) {
    var a = data.areas[areaId];
    return a ? 'c-' + a.colour : '';
  }

  function phaseOf(id) {
    for (var i = 0; i < data.routine.phases.length; i++) {
      if (data.routine.phases[i].id === id) { return data.routine.phases[i]; }
    }
    return null;
  }

  function required(day) {
    return day ? day.due.filter(function (id) { return !data.steps[id].optional; }) : [];
  }

  function doneCount(date) {
    var day = data.dayMap[date];
    return required(day).filter(function (id) { return data.done[date + '|' + id]; }).length;
  }

  function tabFromHash() {
    var h = location.hash.replace('#', '');
    return ['today', 'plan', 'products', 'checkin', 'notes'].indexOf(h) >= 0 ? h : 'today';
  }

  // ── drawing ──

  function render() {
    if (!data) { return; }
    renderPhase();
    renderWeek();
    renderTabs();
    var page = $('page');
    page.textContent = '';
    if (tab === 'today') { renderToday(page); }
    if (tab === 'plan') { renderPlan(page); }
    if (tab === 'products') { renderProducts(page); }
    if (tab === 'checkin') { renderCheckin(page); }
    if (tab === 'notes') { renderNotes(page); }
  }

  function renderPhase() {
    var line = $('phase');
    line.textContent = '';
    var today = data.dayMap[data.today];
    var p = today && phaseOf(today.phase);
    if (!p) { line.textContent = 'The routine has not started yet.'; return; }
    var b = el('b', null, p.name);
    line.appendChild(b);
    if (p.until) {
      var week = Math.floor((parse(data.today) - parse(p.from)) / 86400000 / 7) + 1;
      var weeks = Math.round((parse(p.until) - parse(p.from)) / 86400000 / 7);
      line.appendChild(document.createTextNode(' · week ' + week + ' of ' + weeks + ' · until ' + dayMonth(p.until)));
    } else {
      line.appendChild(document.createTextNode(' · since ' + dayMonth(p.from)));
    }
  }

  // Seven days, Monday to Sunday, each with a ring that fills as its steps are ticked.
  function renderWeek() {
    var strip = $('week');
    strip.textContent = '';
    var mon = monday(chosen);
    var first = data.days.length ? data.days[0].date : data.today;
    var prev = button('nav', '‹', 'Week before', function () { chosen = addDays(chosen, -7); if (chosen < first) { chosen = first; } render(); });
    prev.disabled = mon <= first;
    strip.appendChild(prev);
    for (var i = 0; i < 7; i++) {
      (function (date) {
        var day = data.dayMap[date];
        var total = required(day).length;
        var done = doneCount(date);
        var b = button('day', null, short(date) + (total ? ': ' + done + ' of ' + total + ' done' : ''), function () {
          chosen = date;
          if (tab !== 'today') { setTab('today'); } else { render(); }
        });
        b.appendChild(el('span', 'dn', DAY_NAMES[i]));
        var ring = el('span', 'ring');
        ring.style.setProperty('--p', total && date <= data.today ? done / total : 0);
        ring.appendChild(el('span', null, String(parse(date).getUTCDate())));
        b.appendChild(ring);
        if (date === data.today) { b.classList.add('today'); }
        if (date === chosen) { b.classList.add('on'); }
        if (date > data.today) { b.classList.add('later'); }
        if (total && done === total && date <= data.today) { b.classList.add('full'); }
        if (!day) { b.disabled = true; b.classList.add('later'); }
        strip.appendChild(b);
      })(addDays(mon, i));
    }
    var last = data.days.length ? data.days[data.days.length - 1].date : data.today;
    var next = button('nav', '›', 'Week after', function () { chosen = addDays(chosen, 7); if (chosen > last) { chosen = last; } render(); });
    next.disabled = addDays(mon, 7) > last;
    strip.appendChild(next);
  }

  function renderTabs() {
    var nav = $('tabs');
    nav.textContent = '';
    TABS.forEach(function (t) {
      var b = button('tab' + (t.id === tab ? ' on' : ''), t.name, null, function () {
        // The Today tab always means today, whichever day the week strip was on.
        if (t.id === 'today') { chosen = data.today; }
        setTab(t.id);
      });
      if (t.id === 'checkin' && needsCheckin()) { b.textContent = t.name + ' ·'; b.title = 'This week has no check-in yet'; }
      nav.appendChild(b);
    });
  }

  function setTab(id) {
    tab = id;
    history.replaceState(null, '', id === 'today' ? location.pathname : '#' + id);
    render();
    window.scrollTo(0, 0);
  }

  // ── Today ──

  // The moment to look at now: bedtime from nine in the evening, else the first one with something left.
  function nowMoment(day) {
    if (chosen !== data.today) { return null; }
    if (new Date().getHours() >= 21) { return 'bed'; }
    for (var i = 0; i < data.routine.moments.length; i++) {
      var m = data.routine.moments[i].id;
      var left = day.due.some(function (id) { return data.steps[id].moment === m && !data.steps[id].optional && !data.done[chosen + '|' + id]; });
      if (left) { return m; }
    }
    return null;
  }

  function renderToday(page) {
    var day = data.dayMap[chosen];
    var head = el('div', 'dayhead');
    var when = chosen === data.today ? 'Today' : chosen === addDays(data.today, 1) ? 'Tomorrow'
      : chosen === addDays(data.today, -1) ? 'Yesterday' : LONG_DAYS[weekday(chosen)];
    head.appendChild(el('span', 'when', when + ' · ' + dayMonth(chosen)));
    if (day) {
      var total = required(day).length;
      head.appendChild(el('span', 'count', doneCount(chosen) + ' of ' + total + ' done'));
    }
    page.appendChild(head);

    if (chosen === data.today && data.weather) {
      var w = el('div', 'notice calm', data.weather);
      page.appendChild(w);
    }
    if (!day) { page.appendChild(el('p', 'empty', 'Nothing on this day.')); return; }
    if (chosen > addDays(data.today, 1)) {
      page.appendChild(el('p', 'empty', 'Still to come: a look ahead. Ticking opens on the day.'));
    }

    var now = nowMoment(day);
    data.routine.moments.forEach(function (m) {
      var ids = day.due.filter(function (id) { return data.steps[id].moment === m.id; });
      if (!ids.length) { return; }
      var h = el('h2', null, m.name);
      var left = ids.filter(function (id) { return !data.steps[id].optional && !data.done[chosen + '|' + id]; }).length;
      if (m.id === now) { h.appendChild(el('span', 'aside', 'now')); }
      else if (!left) { h.appendChild(el('span', 'aside', 'all done')); }
      page.appendChild(h);
      var list = el('div', 'list');
      ids.forEach(function (id) { list.appendChild(stepCard(data.steps[id])); });
      page.appendChild(list);
    });

    var foot = el('div', 'reminders');
    foot.appendChild(el('span', null, data.reminders
      ? 'Phone reminders are on: the morning list on days that differ, Night cream at bedtime, the Sunday check-in.'
      : 'Phone reminders are off.'));
    foot.appendChild(button('btn small', data.reminders ? 'Turn off' : 'Turn on', null, function () {
      send('PUT', '/api/settings', { reminders: !data.reminders });
    }));
    page.appendChild(foot);
  }

  function stepCard(s) {
    var key = chosen + '|' + s.id;
    var done = !!data.done[key];
    var card = el('div', 'card ' + areaClass(s.area) + (done ? ' done' : '') + (open[s.id] ? ' open' : ''));
    var row = el('div', 'row');
    var tick = button('tick' + (done ? ' on' : ''), null, done ? 'Not done' : 'Done', function () {
      data.done[key] = !done;   // shows at once; the answer from the server confirms it
      render();
      send('PUT', '/api/ticks', { date: chosen, step: s.id, done: !done });
    });
    tick.disabled = chosen > addDays(data.today, 1);
    row.appendChild(tick);
    var grow = el('div', 'grow');
    grow.appendChild(el('div', 'title', s.title));
    var sub = el('div', 'sub');
    var area = data.areas[s.area];
    if (area) { sub.appendChild(el('span', 'area', area.name)); }
    if (s.optional) { sub.appendChild(el('span', 'opt', 'if needed')); }
    grow.appendChild(sub);
    grow.addEventListener('click', function () { open[s.id] = !open[s.id]; render(); });
    row.appendChild(grow);
    if (s.minutes) { row.appendChild(el('span', 'mins', s.minutes)); }
    card.appendChild(row);
    if (open[s.id]) {
      var detail = el('div', 'detail');
      detail.appendChild(el('p', null, s.how));
      if (s.id === 'fourweeks') { detail.appendChild(progress()); }
      var p = s.product && data.products[s.product];
      if (p) { detail.appendChild(productLine(p)); }
      card.appendChild(detail);
    }
    return card;
  }

  function productLine(p) {
    var line = el('div', 'product');
    var text = p.name + (p.detail ? ' · ' + p.detail : '');
    if (p.url) {
      var a = el('a', null, text);
      a.href = p.url;
      a.target = '_blank';
      a.rel = 'noopener';
      line.appendChild(a);
      if (p.shop) { line.appendChild(document.createTextNode(' · ' + p.shop)); }
    } else {
      line.appendChild(document.createTextNode(text + (p.shop ? ' · ' + p.shop : '')));
    }
    line.appendChild(document.createTextNode(' '));
    line.appendChild(cartButton(p));
    return line;
  }

  function cartButton(p) {
    if (carted[p.id]) { return el('span', 'have', 'On Cart’s ' + data.cartList + ' list ✓'); }
    return button('btn small', p.have ? 'Running low' : 'Add to Cart',
      'Put it on Cart’s ' + data.cartList + ' list', function (e) {
        var b = e.currentTarget;
        b.disabled = true;
        b.textContent = 'Adding…';
        send('POST', '/api/cart', { product: p.id }).then(function (answer) {
          if (answer && answer.added) { carted[p.id] = true; }
          render();
        });
      });
  }

  // ── Plan: the week, in either phase ──

  function renderPlan(page) {
    var today = data.dayMap[data.today];
    if (!planPhase) { planPhase = today ? today.phase : data.routine.phases[0].id; }
    var sw = el('div', 'switch');
    data.routine.phases.forEach(function (p) {
      sw.appendChild(button('tab' + (p.id === planPhase ? ' on' : ''), p.name + (p.until ? ' · until ' + dayMonth(p.until) : ' · from ' + dayMonth(p.from)), null,
        function () { planPhase = p.id; render(); }));
    });
    page.appendChild(sw);
    var phase = phaseOf(planPhase);
    if (phase.about) { page.appendChild(el('p', 'empty', phase.about)); }

    var daily = [];
    var byDay = [[], [], [], [], [], [], []];
    data.routine.steps.forEach(function (s) {
      var days = (s.days || {})[planPhase];
      if (!days || !days.length) { return; }
      if (days.length === 7) { daily.push(s); return; }
      days.forEach(function (d) { byDay[d - 1].push(s); });
    });

    page.appendChild(el('h2', null, 'Days that differ'));
    var list = el('div', 'plan');
    var isNow = today && today.phase === planPhase;
    byDay.forEach(function (steps, i) {
      var card = el('div', 'card' + (isNow && weekday(data.today) === i ? ' now' : ''));
      card.appendChild(el('div', 'dname', LONG_DAYS[i]));
      var items = el('div', 'items');
      var real = steps.filter(function (s) { return !s.optional; });
      if (!real.length) { items.textContent = 'Nothing extra: the everyday steps only.'; }
      real.forEach(function (s, k) {
        if (k) { items.appendChild(document.createTextNode(' · ')); }
        items.appendChild(el('b', null, s.title));
        if (s.minutes) { items.appendChild(document.createTextNode(' (' + s.minutes + ')')); }
      });
      card.appendChild(items);
      list.appendChild(card);
    });
    page.appendChild(list);

    page.appendChild(el('h2', null, 'Every day'));
    var every = el('div', 'list');
    daily.forEach(function (s) {
      var card = el('div', 'card ' + areaClass(s.area));
      card.appendChild(el('div', 'title', s.title));
      var sub = el('div', 'sub');
      var m = data.routine.moments.filter(function (x) { return x.id === s.moment; })[0];
      sub.appendChild(el('span', 'area', data.areas[s.area].name));
      if (m) { sub.appendChild(el('span', null, m.name)); }
      if (s.optional) { sub.appendChild(el('span', 'opt', 'if needed')); }
      card.appendChild(sub);
      every.appendChild(card);
    });
    page.appendChild(every);
  }

  // ── Products ──

  function renderProducts(page) {
    var mine = data.routine.products.filter(function (p) { return p.have; });
    var toGet = data.routine.products.filter(function (p) { return !p.have; });
    [['To buy', toGet], ['Have', mine]].forEach(function (group) {
      if (!group[1].length) { return; }
      page.appendChild(el('h2', null, group[0]));
      var list = el('div', 'list');
      group[1].forEach(function (p) {
        var card = el('div', 'card ' + areaClass(p.area));
        card.appendChild(el('div', 'pname', p.name));
        var meta = el('div', 'pmeta');
        meta.appendChild(document.createTextNode([p.use, p.detail].filter(Boolean).join(' · ')));
        if (p.url) {
          meta.appendChild(document.createTextNode(' · '));
          var a = el('a', null, p.shop || 'Shop');
          a.href = p.url;
          a.target = '_blank';
          a.rel = 'noopener';
          meta.appendChild(a);
        } else if (p.shop) {
          meta.appendChild(document.createTextNode(' · ' + p.shop));
        }
        card.appendChild(meta);
        var tools = el('div', 'ptools');
        tools.appendChild(cartButton(p));
        card.appendChild(tools);
        list.appendChild(card);
      });
      page.appendChild(list);
    });
    if (data.routine.shopping) { page.appendChild(el('p', 'empty', data.routine.shopping)); }
  }

  // ── Check-in: once a week, how bad each problem was ──

  function needsCheckin() {
    var mon = monday(data.today);
    return weekday(data.today) >= 5 && !data.ratings.some(function (r) { return r.week === mon; });
  }

  function score(week, q) {
    for (var i = 0; i < data.ratings.length; i++) {
      if (data.ratings[i].week === week && data.ratings[i].question === q) { return data.ratings[i].score; }
    }
    return null;
  }

  function renderCheckin(page) {
    var c = data.routine.checkin;
    var week = monday(data.today);
    page.appendChild(el('h2', null, 'This week · from ' + dayMonth(week)));
    var list = el('div', 'list');
    c.questions.forEach(function (q) {
      var card = el('div', 'card ' + areaClass(q.area));
      card.appendChild(el('div', 'title', q.name));
      var seg = el('div', 'seg');
      var now = score(week, q.id);
      c.scale.forEach(function (label, n) {
        seg.appendChild(button('segbtn' + (now === n ? ' on' : ''), label, null, function () {
          send('PUT', '/api/ratings', { week: week, question: q.id, score: now === n ? null : n });
        }));
      });
      card.appendChild(seg);
      list.appendChild(card);
    });
    page.appendChild(list);
    page.appendChild(el('p', 'empty', c.about));
    page.appendChild(el('h2', null, 'Over the weeks'));
    page.appendChild(progress());
  }

  // Each problem as a row of weeks, a fuller dot for a worse week: is it getting better?
  function progress() {
    var weeks = [];
    data.ratings.forEach(function (r) { if (weeks.indexOf(r.week) < 0) { weeks.push(r.week); } });
    weeks.sort();
    var box = el('div', 'trend');
    if (!weeks.length) { box.appendChild(el('p', 'empty', 'No check-ins yet. The first one is this week.')); return box; }
    var c = data.routine.checkin;
    var top = c.scale.length - 1;
    c.questions.forEach(function (q) {
      var row = el('div', 'trow ' + areaClass(q.area));
      row.appendChild(el('span', 'tname', q.name));
      var dots = el('span', 'dots');
      weeks.slice(-12).forEach(function (w) {
        var s = score(w, q.id);
        var d = el('span', 'dot');
        d.title = 'Week of ' + dayMonth(w) + ': ' + (s === null ? 'no answer' : c.scale[s]);
        if (s === null) { d.classList.add('none'); } else { d.style.setProperty('--s', top ? s / top : 0); }
        dots.appendChild(d);
      });
      row.appendChild(dots);
      var answered = weeks.filter(function (w) { return score(w, q.id) !== null; });
      if (answered.length >= 2) {
        var a = score(answered[0], q.id);
        var b = score(answered[answered.length - 1], q.id);
        row.appendChild(el('span', 'tsay', b < a ? 'better' : b > a ? 'worse' : 'same'));
      }
      box.appendChild(row);
    });
    return box;
  }

  // ── Notes ──

  function renderNotes(page) {
    data.routine.areas.forEach(function (a) {
      var notes = data.routine.notes.filter(function (n) { return n.area === a.id; });
      if (!notes.length) { return; }
      page.appendChild(el('h2', null, a.name));
      var ul = el('ul', 'notes c-' + a.colour);
      notes.forEach(function (n) { ul.appendChild(el('li', null, n.text)); });
      page.appendChild(ul);
    });
    page.appendChild(el('h2', null, 'When to see a doctor'));
    var ul = el('ul', 'notes');
    data.routine.doctor.forEach(function (t) { ul.appendChild(el('li', null, t)); });
    page.appendChild(ul);
  }

  window.addEventListener('hashchange', function () { tab = tabFromHash(); render(); });
  // Back on the page after a while (the phone's app switcher): fetch again, the day may have moved on.
  document.addEventListener('visibilitychange', function () { if (!document.hidden) { load(); } });
  load();
})();
