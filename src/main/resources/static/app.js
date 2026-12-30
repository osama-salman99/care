// iOS Safari only applies :active (the pressed look) once some touch listener exists.
document.addEventListener('touchstart', function () {}, { passive: true });
(function () {
  'use strict';

  var TABS = [
    { id: 'today', name: 'Today' },
    { id: 'plan', name: 'Plan' },
    { id: 'products', name: 'Products' },
    { id: 'checkin', name: 'Check-in' }
  ];
  var DAY_NAMES = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
  var LONG_DAYS = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];
  var MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

  var csrf = null;
  var data = null;
  // The widths at which the page spreads into two and three columns (spread, below).
  var wide = matchMedia('(min-width: 720px)'), wider = matchMedia('(min-width: 1120px)');
  // A phone on its side: two columns on any width, the first one (what to do now) beside the sections on the right.
  var side = matchMedia('(orientation: landscape) and (min-width: 560px) and (max-width: 1000px) and (max-height: 480px)');
  // What the page shows, kept across redraws: the section, the chosen day, the opened cards,
  // the phase shown on the Plan, and which products just went to Cart.
  var tab = tabFromHash();
  var chosen = null;
  // The step a tapped reminder is about: Today opens with it in the Next card, ready to tick or skip.
  var focus = null;
  var open = {};
  // Done steps move to a group of their own at the bottom, but not under the finger: the layout is held
  // for a moment after each tick, then the cards slide to their new places.
  var held = null;        // { day, groups: [{ key, moment, ids }] } as shown, while the layout is held
  var holdTimer = null;
  var planPhase = null;
  var carted = {};
  var bought = {};
  var picking = false;    // the Add card's list of steps is open
  var editing = null;     // { kind, id, draft, sure }: the item being changed, and the change not saved yet
  var listing = null;     // the kind whose items are listed, from the Plan's setup
  // Each section keeps the editor or list it was left on, unsaved change and all, until it is opened again:
  // a tap on another section or a day in the week strip threw a half-made change away without a word.
  var parked = {};
  function park() { if (editing || listing) { parked[tab] = { editing: editing, listing: listing }; } }

  var $ = function (id) { return document.getElementById(id); };

  // How things move, the same figures as app.css: a small change of state, a panel or a screen, and something leaving.
  var QUICK = 180, MOVE = 280, LEAVE = 160;
  var EASE = 'cubic-bezier(.2,.8,.2,1)', EASE_OUT = 'cubic-bezier(.4,0,1,1)';
  function stillPlease() { return !Element.prototype.animate || matchMedia('(prefers-reduced-motion: reduce)').matches; }

  // Moves, fades or uncovers one element without lifting it out of the page: the numbers registered in app.css (which says
  // why) change, and the element is painted by them. Frames hold x and y (px), show (0 to 1) and cutY, how much of the foot
  // is hidden, with `corner` as its rounding. An element has one move at a time: a new one ends the last. The styles it
  // needs go when it ends. An iPhone moves it by the real thing instead: it never blinked there, and runs smoothly beside a
  // busy page, which a number does not.
  var SMOOTH = window.CSS && CSS.supports('-webkit-touch-callout', 'none');
  function paintMove(x, frames, opts, corner) {
    if (!x.animate) { return null; }
    if (x._paint) { x._paint.over(); }   // with its styles, which the next one may not need
    var has = function (k) { return frames.some(function (f) { return k in f; }); };
    var slides = has('x') || has('y'), fades = has('show'), cuts = has('cutY'), used = {};
    var cut = function (v) { return 'inset(0 0 ' + v + ' 0 round ' + corner + ')'; };
    if (!SMOOTH) {
      if (slides) { used.translate = 'var(--slide-x) var(--slide-y)'; }
      if (fades) { used.opacity = 'var(--show)'; }
      if (cuts) { used.clipPath = cut('var(--cut-y)'); }
    }
    Object.keys(used).forEach(function (k) { x.style[k] = used[k]; });
    var a = x.animate(frames.map(function (f) {
      var out = {};
      if (slides) {
        if (SMOOTH) { out.translate = (f.x || 0) + 'px ' + (f.y || 0) + 'px'; }
        else { out['--slide-x'] = (f.x || 0) + 'px'; out['--slide-y'] = (f.y || 0) + 'px'; }
      }
      if (fades) { out[SMOOTH ? 'opacity' : '--show'] = f.show; }
      if (cuts) { out[SMOOTH ? 'clipPath' : '--cut-y'] = SMOOTH ? cut((f.cutY || 0) + 'px') : (f.cutY || 0) + 'px'; }
      return out;
    }), opts);
    x._paint = a;
    var clear = function () {
      if (x._paint !== a) { return; }
      x._paint = null;
      Object.keys(used).forEach(function (k) { x.style[k] = ''; });
    };
    a.over = function () { clear(); a.cancel(); };
    a.oncancel = clear;
    if (opts.fill !== 'forwards') { a.onfinish = clear; }
    return a;
  }

  // ── talking to the server ──

  // Signed out (the login expired): the wall answers every call with a redirect to the sign-in page, which a
  // fetch can't follow across sites ("Failed to fetch", iOS "Load failed"). Asked not to follow it, the answer
  // says so, and the notice offers the way back in. A signed-in account without Care gets 403 "no access".
  var SIGNED_OUT = 'Signed out. Sign in again to carry on.';
  function signedOut(r) { return r.type === 'opaqueredirect' || r.status === 401; }
  function signIn() { location.reload(); }
  function noAccess(r) {
    if (r.status !== 403) { return Promise.resolve(false); }
    return r.clone().json().then(function (e) { return e.error === 'no access'; }).catch(function () { return false; });
  }
  function failed(e) { problem(e.message, e.message === SIGNED_OUT ? { label: 'Sign in', run: signIn } : null); }

  function csrfToken(force) {
    if (csrf && !force) { return Promise.resolve(csrf); }
    return fetch('/api/csrf', { credentials: 'same-origin', redirect: 'manual' })
      .then(function (r) {
        if (signedOut(r)) { throw new Error(SIGNED_OUT); }
        return r.ok ? r.json() : Promise.reject(new Error('That did not save (' + r.status + ').'));
      })
      .then(function (token) { csrf = token; return token; });
  }

  // Every change answers with everything; the page redraws from it.
  // Every change counts up; an answer from before the latest change is old news and is not drawn, or it would
  // bring back a step just skipped or ticked (a slow reload landing after a Skip did).
  var changes = 0;
  function send(method, path, body, retry) {
    var mine = retry ? changes : ++changes;
    return csrfToken(retry).then(function (token) {
      var headers = { 'Content-Type': 'application/json' };
      headers[token.headerName] = token.token;
      return fetch(path, { method: method, credentials: 'same-origin', redirect: 'manual', headers: headers, body: JSON.stringify(body) });
    }).then(function (r) {
      if (signedOut(r)) { throw new Error(SIGNED_OUT); }
      // A token from before a deploy: the retry gets a fresh one and handles its own answer, so it is not taken twice.
      if (r.status === 403 && !retry) { return send(method, path, body, true); }
      if (r.status === 403) {
        return noAccess(r).then(function (none) {
          throw new Error(none ? 'This account can look at Care but not change it.' : 'That did not save (403).');
        });
      }
      if (!r.ok) {
        return r.json().catch(function () { return {}; }).then(function (e) {
          throw new Error(e.message || 'That did not save (' + r.status + ').');
        });
      }
      return r.text().then(function (text) {
        var answer = JSON.parse(text);
        problem(null);
        // The newest answer is the phone's copy for the next opening, and the one a reload compares against.
        if (answer.routine && mine === changes) { 
          lastAnswer = text; keep(text);
          // The change is already on screen and may still be moving: the answer is drawn once it has come to rest, or the
          // redraw would cut the move short.
          afterGlide(function () { if (mine === changes) { glide(function () { take(answer); render(); }); } });
        }
        return answer;
      });
    }).catch(function (e) {
      // No connection: the browser's own words ("Failed to fetch", iOS "Load failed") mean nothing to anyone.
      failed(e instanceof TypeError ? new Error('No connection, so that was not saved.') : e);
      // A tick or skip shows before the server answers; one that did not save goes back to what the server has.
      // A later change still on its way redraws everything itself.
      if (data && mine === changes && !editing) {
        afterGlide(function () { if (mine === changes && !editing) { glide(function () { take(JSON.parse(taken)); render(); }); } });
      }
      return null;
    });
  }

  var lastAnswer = null;

  // ── the phone's copy of the routine ──
  // The home-screen app keeps the last routine it was sent (osmosisSnap, from the shared opening script; absent in an
  // older copy of that script or a browser tab), so an opening draws it at once instead of waiting for the server.
  // It is your own routine and ticks, so a copy up to three days old is fine: the day it is for is moved on to
  // today by the clock (rollDay) and the server's answer follows within a moment.
  var KEPT = 'care', KEPT_FOR = 3 * 864e5;
  var fromKept = false;   // what is on screen came from the phone's copy, not yet from the server
  function keep(text) { if (window.osmosisSnap) { window.osmosisSnap.keep(KEPT, text); } }
  function forgetKept() {
    if (window.osmosisSnap) { window.osmosisSnap.forget(); }
    try { localStorage.removeItem('care-push-sent'); } catch (e) {}
  }
  function afterOpening(run) { (window.osmosisStartDone || Promise.resolve()).then(run, run); }
  function drawKept() {
    var snap = window.osmosisSnap, text = snap && snap.get(KEPT, KEPT_FOR);
    if (!text || data) { return; }
    try { take(JSON.parse(text)); } catch (e) { data = null; return; }
    // A copy from before six this morning: drawn for today only when today is among its days; if not, wait for the server.
    var now = dayOnClock(), moved = !!now && now > data.today;
    if (moved && !rollDay()) { data = null; chosen = null; return; }
    // The same answer from the server then changes nothing on screen; after the day moved on, any answer is drawn.
    if (!moved) { lastAnswer = text; }
    fromKept = true;
    render();
    snap.drawn();
  }

  // The shared opening starts watching the placeholders once the page is parsed. Asked for early, the routine can
  // land before that, and an opening that never saw a placeholder waits for the page to sit still instead (~150 ms
  // more). So the first answer is drawn once the page is parsed, the moment the opening is watching.
  function pageParsed(answer) {
    if (document.readyState !== 'loading') { return answer; }
    return new Promise(function (go) { document.addEventListener('DOMContentLoaded', function () { go(answer); }, { once: true }); });
  }
  function askForCare() { return fetch('/api/care', { credentials: 'same-origin', cache: 'no-store', redirect: 'manual' }); }
  function load() {
    var before = changes;
    // The first load takes the answer the page asked for at the top of its head, before the styles and scripts
    // (about 100 ms sooner); only once, and when that ask failed (no connection then) it asks again.
    var early = window.__boot;
    window.__boot = null;
    // What Cart holds shows only on Products: asked alongside the routine when Products is the screen, otherwise
    // after the opening (ready for a switch to Products), so it never competes with the routine's answer.
    var cartNow = tab === 'products';
    if (cartNow) { lookInCart(); }
    return (early ? early.catch(askForCare) : askForCare())
      .then(function (r) {
        if (signedOut(r)) { forgetKept(); throw new Error(SIGNED_OUT); }
        if (r.ok) { return r.text(); }
        if (r.status === 403) { forgetKept(); }
        return noAccess(r).then(function (none) {
          throw new Error(none ? 'This account has no access to Care.' : 'Could not load the routine (' + r.status + ').');
        });
      })
      .then(pageParsed)
      .then(function (text) {
        // Coming back to the app reloads the routine; an unchanged answer keeps the page as drawn, so nothing flickers.
        // A change made while it was on its way answers with fresher data itself.
        var same = before !== changes || text === lastAnswer;
        if (before === changes) { lastAnswer = text; keep(text); }
        problem(null);
        var overKept = fromKept;
        fromKept = false;
        if (!same) {
          var answer = JSON.parse(text);
          // Over the routine drawn from the phone's copy: after the opening, so nothing swaps while the parts spring in,
          // and gliding, so a card that moved slides to its place.
          if (overKept) {
            afterOpening(function () { if (before === changes) { glide(function () { take(answer); render(); }); } });
          } else { take(answer); render(); }
        }
        if (!cartNow) { afterOpening(lookInCart); }
        refreshPanel();
      })
      .catch(function (e) {
        var gone = e instanceof TypeError;
        if (gone) { e = new Error(data ? 'No connection. This is what Care last loaded.' : 'No connection, so Care could not load.'); }
        // The server down for a moment (a 502 mid-deploy) or no connection: one tap tries again, no need to leave the app.
        if (gone || /\((5\d\d)\)/.test(e.message)) { problem(e.message, { label: 'Try again', run: load }); } else { failed(e); }
      });
  }

  // What is still to buy in Cart, so a product added there (from here or in Cart itself) shows as added,
  // and what was ticked off there, so it counts as at home.
  // Quietly keeps what it knew when Cart can't be reached.
  function lookInCart() {
    fetch('/api/cart', { credentials: 'same-origin', cache: 'no-store' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (answer) {
        if (!answer) { return; }
        var was = JSON.stringify([carted, bought]);
        carted = {};
        answer.inCart.forEach(function (id) { carted[id] = true; });
        bought = {};
        (answer.bought || []).forEach(function (id) { bought[id] = true; });
        // Redrawn only when Cart changed something: a redraw for nothing redrew the Cart buttons a frame late.
        if (tab === 'products' && JSON.stringify([carted, bought]) !== was) { render(); }
      })
      .catch(function () {});
  }

  // The last answer as the server sent it: take() reworks its lists in place, so a change that did not save is put
  // back from this copy (taking the reworked one again threw "added.forEach is not a function" and drew nothing).
  var taken = null;
  function take(answer) {
    taken = JSON.stringify(answer);
    var newDay = !data || data.today !== answer.today;
    data = answer;
    data.dayMap = {};
    data.days.forEach(function (d) { data.dayMap[d.date] = d; });
    data.done = {};
    data.ticks.forEach(function (t) { data.done[t.date + '|' + t.step] = true; });
    data.skipped = {};
    data.skips.forEach(function (k) { data.skipped[k.date + '|' + k.step] = true; });
    // Steps put on a day by hand: the server already counts them among that day's steps.
    var added = answer.added;
    data.added = {};
    added.forEach(function (a) { data.added[a.date + '|' + a.step] = true; });
    data.steps = {};
    data.routine.steps.forEach(function (s) { data.steps[s.id] = s; });
    data.areas = {};
    data.routine.areas.forEach(function (a) { data.areas[a.id] = a; });
    data.kinds = answer.kinds;
    data.products = {};
    data.routine.products.forEach(function (p) { data.products[p.id] = p; });
    // A page left open overnight moves on to the new day by itself.
    if (newDay || !chosen) { chosen = data.today; }
  }

  // A notice above the page; act {label, run} adds a button to it, the way out of what went wrong.
  function problem(text, act) {
    var box = $('problem');
    box.hidden = !text;
    box.textContent = '';
    box.classList.toggle('ask', !!act);
    if (text && act) {
      box.appendChild(el('span', null, text));
      var b = button('btn small', act.label, null, act.run);
      box.appendChild(b);
    } else {
      box.textContent = text || '';
    }
    $('field').classList.toggle('fail', !!text);
    // If the routine can't be loaded, the faint shapes give way to the notice.
    if (text) { document.querySelectorAll('.ghost').forEach(function (g) { g.remove(); }); }
  }

  // ── dates ──

  // A day runs from six in the morning to six the next morning, as on the server.
  var DAY_STARTS = 6;
  function parse(s) { var p = s.split('-'); return new Date(Date.UTC(+p[0], +p[1] - 1, +p[2])); }
  function iso(d) { return d.toISOString().slice(0, 10); }
  function addDays(s, n) { var d = parse(s); d.setUTCDate(d.getUTCDate() + n); return iso(d); }
  function weekday(s) { return (parse(s).getUTCDay() + 6) % 7; }   // 0 = Monday
  function monday(s) { return addDays(s, -weekday(s)); }
  function short(s) { var d = parse(s); return DAY_NAMES[weekday(s)] + ' ' + d.getUTCDate() + ' ' + MONTHS[d.getUTCMonth()]; }
  function dayMonth(s) { var d = parse(s); return d.getUTCDate() + ' ' + MONTHS[d.getUTCMonth()]; }

  // Care's day by the phone's own clock, starting at six in the morning, as the server counts it in its time zone.
  // The phone's local time needs no zone data, so a reopen's kept routine is drawn at once.
  function dayOnClock(now) {
    var here = new Date(now === undefined ? Date.now() : now);
    var d = here.getFullYear() + '-' + String(here.getMonth() + 1).padStart(2, '0') + '-' + String(here.getDate()).padStart(2, '0');
    return here.getHours() < DAY_STARTS ? addDays(d, -1) : d;
  }

  // Back on the page after the day moved on (left open overnight, or the routine kept from yesterday): today becomes
  // the new day at once, before the server answers, so yesterday's ticks never show as today's. What only the server
  // knows about the new day (its reminders, the weather) waits for its answer. False when nothing changed, or when the
  // new day is not among the days the page has (then the server's answer has to bring it).
  function rollDay() {
    var now = dayOnClock();
    if (!data || !now || now <= data.today || !data.dayMap[now]) { return false; }
    if (chosen === data.today) { chosen = now; }
    data.today = now;
    data.daily = {};
    data.weather = null;
    lastAnswer = null;   // whatever the server says next is drawn, even if it is the answer already shown
    return true;
  }

  // ── helpers ──

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) { e.className = cls; }
    if (text !== undefined && text !== null) { e.textContent = text; }
    return e;
  }

  // A row of short facts (what it's for, the size, the shop), set apart by space rather than a separator.
  function facts(cls, list) {
    var row = el('div', cls + ' facts');
    list.filter(Boolean).forEach(function (f) { row.appendChild(el('span', null, f)); });
    return row;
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

  // What the day's ring counts: every step but the optional ones. A skipped step counts as missed.
  function required(day) {
    return day ? day.due.filter(function (id) { return !data.steps[id].optional; }) : [];
  }

  // Skipped on purpose, or a past day's step that was never ticked: once a day is over, what is left is skipped.
  // Either way it counts as missed in the ring.
  function isSkipped(date, id) {
    return !!data.skipped[date + '|' + id] || (date < data.today && !data.done[date + '|' + id]);
  }

  function doneCount(date) {
    var day = data.dayMap[date];
    return required(day).filter(function (id) { return data.done[date + '|' + id]; }).length;
  }

  function tabFromHash() {
    var h = location.hash.replace('#', '');
    return ['today', 'plan', 'products', 'checkin'].indexOf(h) >= 0 ? h : 'today';
  }

  // The address says where to open: a section (#plan), or a reminder's step (#do=multivitamin), which opens today's Today
  // with that step in the Next card. The step's address is then taken away again, so a reload opens plain Today.
  function readHash() {
    var h = location.hash.replace('#', '');
    if (h.indexOf('do=') !== 0) { tab = tabFromHash(); return; }
    focus = decodeURIComponent(h.slice(3));
    park();
    tab = 'today';
    editing = null;
    listing = null;
    chosen = data ? data.today : null;
    history.replaceState(null, '', location.pathname);
    var page = $('page');
    if (page) { page.scrollTop = 0; }
  }

  // ── drawing ──

  function render() {
    if (!data) { return; }
    var rings = ringsNow();
    draw();
    tweenRings(rings);
  }

  // The rings fill from where they were to where they are now, instead of jumping (--p is registered in app.css).
  function ringEls() {
    var out = {};
    document.querySelectorAll('.week .day .ring').forEach(function (r, i) { out['d' + i] = r; });
    var big = document.querySelector('#page .bigring'), count = document.querySelector('#page .dayhead .count');
    if (big) { out.big = big; }
    if (count) { out.count = count; }
    return out;
  }
  function ringsNow() {
    var els = ringEls(), out = {};
    Object.keys(els).forEach(function (k) { out[k] = parseFloat(getComputedStyle(els[k]).getPropertyValue('--p')) || 0; });
    return out;
  }
  function tweenRings(was) {
    if (stillPlease()) { return; }
    var els = ringEls();
    Object.keys(els).forEach(function (k) {
      var to = parseFloat(els[k].style.getPropertyValue('--p')) || 0;
      if (was[k] === undefined || Math.abs(was[k] - to) < 0.001) { return; }
      els[k].animate([{ '--p': was[k] }, { '--p': to }], { duration: MOVE, easing: EASE });
    });
  }

  // A change in the list of steps (a card opened or closed, a step moved, added or taken off): each card glides from
  // where it was to its new place, a card that grew unfolds downward, and a new one fades in, so the cards below glide
  // instead of jumping. A card that shrank or changed its state (ticked, skipped) keeps its old self on top, which
  // folds up and fades out over the new one: closing is opening run backwards, and a tick never cuts from one look to
  // the other. Less motion: new cards and changed ones still fade, nothing moves.
  var glideEnd = 0;
  function afterGlide(run) { var left = glideEnd - performance.now(); if (left > 0) { setTimeout(run, left + 20); } else { run(); } }
  function glide(update) {
    var still = stillPlease(), moved = false;
    var keyed = function () {
      var out = {};
      document.querySelectorAll('#page .card[data-step]').forEach(function (c) { out['s:' + c.dataset.step] = c; });
      document.querySelectorAll('#page .card[data-question]').forEach(function (c) { out['q:' + c.dataset.question] = c; });
      document.querySelectorAll('#page section[data-group] > h2').forEach(function (h) { out['h:' + h.parentNode.dataset.group] = h; });
      var add = document.querySelector('#page .addcard');
      if (add) { out.add = add; }
      // The card a group's rows lie on: first, so its rows are measured before anything moves.
      document.querySelectorAll('#page section[data-group] > .rows').forEach(function (l) { out['l:' + l.parentNode.dataset.group] = l; });
      return out;
    };
    var from = {};
    var was = keyed();
    Object.keys(was).forEach(function (k) { var r = was[k].getBoundingClientRect(); from[k] = { top: r.top, left: r.left, h: r.height, el: was[k], cls: was[k].className }; });
    update();
    var now = keyed();
    var at = {};
    Object.keys(now).forEach(function (k) { at[k] = now[k].getBoundingClientRect(); });
    // A group's rows glide by themselves; the card behind them stretches from its old size and place to the new one.
    var sheet = function (x, r, f) {
      var way = { duration: f && !still ? MOVE : QUICK, easing: EASE, pseudoElement: '::before' };
      if (!f) { x.animate([{ '--show': 0 }, { '--show': 1 }], way); return; }
      var top = f.top - r.top, bottom = r.bottom - f.top - f.h, dx = f.left - r.left;
      if (still || (Math.abs(top) < 1 && Math.abs(bottom) < 1 && Math.abs(dx) < 1)) { return; }
      moved = true;
      x.animate([{ top: top + 'px', bottom: bottom + 'px', '--slide-x': dx + 'px' }, { top: 0, bottom: 0, '--slide-x': '0px' }], way);
    };
    Object.keys(now).forEach(function (k) {
      var x = now[k], r = at[k], f = from[k];
      if (x.classList.contains('rows')) { sheet(x, r, f); return; }
      if (!f) { paintMove(x, [{ show: 0 }, { show: 1 }], { duration: QUICK, easing: EASE }); return; }
      var dy = f.top - r.top, dh = r.height - f.h, frames = [{}, {}];
      // On a wide screen a group can move into the next column, so it glides sideways as well.
      var dx = Math.abs(f.left - r.left) < 1 ? 0 : f.left - r.left;
      if (still) { dx = dy = 0; }
      var slides = dx || Math.abs(dy) >= 1;
      if (slides) { frames[0].x = dx; frames[0].y = dy; }
      var cs = getComputedStyle(x);
      var round = [cs.borderTopLeftRadius, cs.borderTopRightRadius, cs.borderBottomRightRadius, cs.borderBottomLeftRadius].join(' ');
      var grows = dh >= 1 && !still;
      if (grows) { frames[0].cutY = dh; }
      if (slides || grows) { moved = true; paintMove(x, frames, { duration: MOVE, easing: EASE }, round); }
      if (f.el === x || !x.classList.contains('card') || dh >= 1 || (dh > -1 && f.cls === x.className)) { return; }
      moved = true;
      var old = f.el;
      ['step', 'question'].forEach(function (d) { delete old.dataset[d]; });
      old.classList.add('leaving');
      // Its place in the group, for the corners and the line above it.
      old.classList.toggle('top', !x.previousElementSibling);
      old.classList.toggle('end', !x.nextElementSibling);
      old.setAttribute('aria-hidden', 'true');
      old.style.cssText = 'left:' + x.offsetLeft + 'px;top:' + x.offsetTop + 'px;width:' + x.offsetWidth + 'px;height:' + f.h + 'px';
      x.parentNode.insertBefore(old, x.nextSibling);
      var gone = [{ show: 1 }, { show: 0 }];
      if (slides) { gone[0].x = dx; gone[0].y = dy; }
      if (dh < 0 && !still) { gone[1].cutY = -dh; }
      var fade = paintMove(old, gone, { duration: MOVE, easing: EASE, fill: 'forwards' }, round);
      fade.onfinish = fade.oncancel = function () { old.remove(); };
    });
    if (moved) { glideEnd = performance.now() + MOVE; }
  }

  function draw() {
    renderWeek();
    renderTabs();
    showBadge();
    var page = $('screen');
    page.textContent = '';
    if (editing) { renderEditor(page); }
    else if (listing) { renderList(page); }
    else {
      if (tab === 'today') { renderToday(page); }
      if (tab === 'plan') { renderPlan(page); }
      if (tab === 'products') { renderProducts(page); }
      if (tab === 'checkin') { renderCheckin(page); }
    }
    spread(page);
  }

  // From 720px wide the page's groups (the Next card, then each heading with its cards) sit side by side: two
  // columns, three from 1120px. Each group stays whole and in the phone's order, down the first column and on into
  // the next. The split is worked out from the groups' heights with every card closed, so opening a card never
  // moves a group to another column. Products and the setup lists lay their cards out in rows instead; a form stays
  // one column. A phone (under 720px) gets the page exactly as before. Turning the screen across 720 or 1120 lays
  // the page out again.
  [wide, wider, side].forEach(function (q) { if (q.addEventListener) { q.addEventListener('change', function () { render(); }); } });
  function spread(page) {
    page.classList.remove('tiles');
    if (!wide.matches && !side.matches) { return; }
    if (!editing && (listing || tab === 'products')) { page.classList.add('tiles'); return; }
    var blocks = [];
    // On a phone on its side another day's name and count stay above both columns.
    var above = side.matches && page.firstElementChild && page.firstElementChild.className === 'dayhead' ? page.firstElementChild : null;
    if (above) { above.remove(); }
    [].slice.call(page.children).forEach(function (k) {
      if (!blocks.length || k.tagName === 'H2' || k.tagName === 'SECTION') { blocks.push({ els: [], h: 0 }); }
      var b = blocks[blocks.length - 1], open = 0;
      k.querySelectorAll('.detail').forEach(function (d) { open += d.offsetHeight + 12; });   // with the margins around it
      b.els.push(k);
      b.h += k.offsetHeight - open + (k.tagName === 'H2' ? 40 : 10);
    });
    var n = Math.min(editing || listing ? 1 : wider.matches ? 3 : 2, blocks.length);
    if (n < 2) {
      var solo = el('div', 'col solo');
      blocks.forEach(function (b) { b.els.forEach(function (k) { solo.appendChild(k); }); });
      page.appendChild(solo);
      if (above) { page.insertBefore(above, solo); }
      return;
    }
    var starts = [0].concat(split(blocks.map(function (b) { return b.h; }), n));
    // On a phone on its side the groups with something left to do stand together on the right, above the Next card,
    // and the ones dealt with on the left. Nothing dealt with yet, or everything: shared out by height as elsewhere.
    if (side.matches && page.querySelector(':scope > .hero')) {
      var dealt = blocks.length;
      while (dealt > 1 && !blocks[dealt - 1].els.some(function (k) {
        return k.querySelector('.card[data-step]:not(.done):not(.skipped), .card[data-question]');
      })) { dealt--; }
      if (dealt > 1 && dealt < blocks.length && blocks[dealt].els[0].dataset.group) { starts = [0, dealt]; }
    }
    var grid = el('div', 'cols'), col = null;
    grid.style.setProperty('--n', n);
    blocks.forEach(function (b, i) {
      if (starts.indexOf(i) >= 0) { col = grid.appendChild(el('div', 'col')); }
      b.els.forEach(function (k) { col.appendChild(k); });
    });
    page.appendChild(grid);
    if (above) { page.insertBefore(above, grid); }
  }
  // Where to start each column after the first, so the tallest column is as short as it can be.
  function split(w, n) {
    var memo = {};
    function best(i, k) {
      var key = i + ',' + k;
      if (memo[key]) { return memo[key]; }
      var r = null, sum = 0;
      if (k === 1) {
        for (var j = i; j < w.length; j++) { sum += w[j]; }
        r = { max: sum, cuts: [] };
      } else {
        for (var e = i + 1; e <= w.length - k + 1; e++) {
          sum += w[e - 1];
          var rest = best(e, k - 1), m = Math.max(sum, rest.max);
          if (!r || m < r.max) { r = { max: m, cuts: [e].concat(rest.cuts) }; }
        }
      }
      memo[key] = r;
      return r;
    }
    return best(0, n).cuts;
  }

  // No number on the home-screen icon: clear one an older version left there.
  var badgeCleared = false;
  function showBadge() {
    if (badgeCleared || !('clearAppBadge' in navigator)) { return; }
    badgeCleared = true;
    navigator.clearAppBadge().catch(function () {});
  }

  // Seven days, Monday to Sunday, each with a ring that fills as its steps are ticked.
  function renderWeek() {
    var strip = $('week');
    strip.textContent = '';
    var mon = monday(chosen);
    var first = data.days.length ? data.days[0].date : data.today;
    var prev = button('nav', '‹', 'Week before', function () {
      swap(tab === 'today' && !editing && !listing ? -1 : 0, function () { chosen = addDays(chosen, -7); if (chosen < first) { chosen = first; } render(); });
    });
    prev.disabled = mon <= first;
    strip.appendChild(prev);
    for (var i = 0; i < 7; i++) {
      (function (date) {
        var day = data.dayMap[date];
        var total = required(day).length;
        var done = doneCount(date);
        var b = button('day', null, short(date) + (total ? ': ' + done + ' of ' + total + ' done' : ''), function () {
          var away = tab !== 'today' || editing || listing;
          swap(away ? (tabDir('today') || -1) : dayDir(date), function () {
            chosen = date;
            if (away) { setTab('today'); } else { render(); }
          });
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
    var next = button('nav', '›', 'Week after', function () {
      swap(tab === 'today' && !editing && !listing ? 1 : 0, function () { chosen = addDays(chosen, 7); if (chosen > last) { chosen = last; } render(); });
    });
    next.disabled = addDays(mon, 7) > last;
    strip.appendChild(next);
  }

  function renderTabs() {
    $('tabs').querySelectorAll('.dt').forEach(function (b) {
      var on = b.dataset.tab === tab;
      b.classList.toggle('on', on);
      if (on) { b.setAttribute('aria-current', 'page'); } else { b.removeAttribute('aria-current'); }
      if (b.dataset.tab === 'checkin' && data) {
        var due = needsCheckin();
        b.classList.toggle('due', due);
        b.title = due ? 'Check-in not done' : '';
      }
    });
    if (pillOn !== tab && !pillWait) { pillGo(pillOn !== null); }
  }

  // The highlight behind the tabs is one piece, as in Health and Deploy: it springs to the tab you open, from wherever
  // it is just now, and can be dragged along the bar; letting go opens the tab under it.
  var SPRING = 'linear(0, .062, .204, .377, .548, .7, .822, .913, .976, 1.016, 1.037, 1.045, 1.045, 1.04, 1.032, 1.024, 1.017, 1.01, 1.006, 1.002, 1)';
  var dock = $('tabs'), dts = [].slice.call(dock.querySelectorAll('.dt')), pillOn = null, pillWait = false, drag = null, dragged = false;
  var pill = dock.insertBefore(el('span', 'dpill'), dts[0]);
  function openTab() { return dts.filter(function (b) { return b.dataset.tab === tab; })[0]; }
  function pillNow() {
    var cs = getComputedStyle(pill);
    return { '--slide-x': cs.getPropertyValue('--slide-x') || '0px', '--slide-y': cs.getPropertyValue('--slide-y') || '0px', width: cs.width };
  }
  function pillAt(x, y, w, h) {
    pill.style.width = w + 'px';
    pill.style.height = h + 'px';
    pill.style.setProperty('--slide-x', x + 'px');
    pill.style.setProperty('--slide-y', y + 'px');
    pill.dataset.end = x < 14 ? 'first' : x + w > dock.clientWidth - 14 ? 'last' : '';   // there it takes the bar's own curve (app.css)
    return { '--slide-x': x + 'px', '--slide-y': y + 'px', width: w + 'px' };
  }
  function pillGo(spring) {
    if (drag && dragged) { return; }
    var b = openTab(), from = pillNow();
    pillOn = tab;
    pill.getAnimations && pill.getAnimations().forEach(function (a) { a.cancel(); });
    var to = pillAt(b.offsetLeft, b.offsetTop, b.offsetWidth, b.offsetHeight);
    if (spring && !stillPlease()) {
      try { pill.animate([from, to], { duration: 500, easing: SPRING }); } catch (e) { pill.animate([from, to], { duration: MOVE, easing: EASE }); }
    }
  }
  // Drawn at once the first time and when the bar changes its shape (the phone turned on its side); otherwise it moves.
  if (window.ResizeObserver) { new ResizeObserver(function () { pillGo(false); }).observe(dock); }
  // The bar stands upright on a phone on its side; big screens show the page enlarged, so the finger's place is scaled back.
  function dragTo(e) {
    var r = dock.getBoundingClientRect(), z = r.width / dock.offsetWidth, up = dts[1].offsetTop > dts[0].offsetTop + 8;
    var at = up ? (e.clientY - r.top) / z - dock.clientTop : (e.clientX - r.left) / z - dock.clientLeft;
    var start = function (b) { return up ? b.offsetTop : b.offsetLeft; }, size = function (b) { return up ? b.offsetHeight : b.offsetWidth; };
    var over = dts.reduce(function (a, b) { return Math.abs(start(b) + size(b) / 2 - at) < Math.abs(start(a) + size(a) / 2 - at) ? b : a; });
    var last = dts[dts.length - 1], place = Math.max(start(dts[0]), Math.min(start(last) + size(last) - size(over), at - size(over) / 2));
    pillAt(up ? over.offsetLeft : place, up ? place : over.offsetTop, over.offsetWidth, over.offsetHeight);
    dts.forEach(function (b) { b.classList.toggle('over', b === over); });
    drag.over = over;
  }
  dock.addEventListener('pointerdown', function (e) {
    dragged = false;
    if (data && e.button === 0 && e.isPrimary) { drag = { id: e.pointerId, x: e.clientX, y: e.clientY, over: null }; }
  });
  dock.addEventListener('pointermove', function (e) {
    if (!drag || e.pointerId !== drag.id) { return; }
    if (!dragged) {
      if (Math.max(Math.abs(e.clientX - drag.x), Math.abs(e.clientY - drag.y)) < 8) { return; }   // a small wobble is still a tap
      dragged = true;
      pill.getAnimations && pill.getAnimations().forEach(function (a) { a.cancel(); });
      dock.classList.add('dragging');
      try { dock.setPointerCapture(e.pointerId); } catch (x) {}
    }
    dragTo(e);
  });
  function dropPill(e, opens) {
    if (!drag || e.pointerId !== drag.id) { return; }
    var over = drag.over;
    drag = null;
    if (!dragged) { return; }   // a plain tap: the click does the rest
    dock.classList.remove('dragging');
    setTimeout(function () { dragged = false; }, 0);
    if (opens && over && over !== openTab()) { openSection(over.dataset.tab); } else { pillGo(true); }
  }
  // On the document: a finger that came down on the bar can lift during a switch, when the bar gets no taps itself.
  document.addEventListener('pointerup', function (e) { dropPill(e, true); });
  document.addEventListener('pointercancel', function (e) { dropPill(e, false); });

  // Once: a tap on a section opens it. The Today tab always means today, whichever day the week strip was on.
  function openSection(id) {
      if (!data) { return; }
      var dir = tabDir(id) || (id === 'today' && !editing && !listing ? dayDir(data.today) : 0) || (editing || listing ? -1 : 0);
      if (id === 'products') { lookInCart(); }
      swap(dir, function () {
        if (id === 'today') { chosen = data.today; }
        setTab(id);
      });
  }
  dts.forEach(function (b) {
    // The click that ends a drag is not a tap.
    b.addEventListener('click', function () { if (dragged) { dragged = false; return; } openSection(b.dataset.tab); });
  });
  renderTabs();

  // ── Moving between screens ──
  // On an iPhone (elsewhere the new screen only slides in, see swap):
  // The old screen's picture slides 24px away from where you are going and fades out while the new one
  // slides in from its own side. Only the pictures move, never the live page; the top bar, the dock and
  // the version badge sit on layers of their own (app.css) and stay still. Less motion: a plain fade.
  // dir: +1 = forward (the next tab, a later day, into an item), -1 = back, 0 = no switch, just redraw.
  var txRules = document.createElement('style');
  document.head.appendChild(txRules);
  // While pictures move, a tap on the bar or the week strip reaches whatever lies behind it, and on the iPhone without
  // a click. Both stand still meanwhile, so the tap is matched to its button by place: the last tap wins.
  var moving = null;   // the switch under way: draw() shows its new screen now if it has not been drawn yet
  var press = null, taken = false;   // a finger that came down during a switch; its tap is dealt with, so skip its click
  function barButton(e) {
    return [].slice.call(document.querySelectorAll('#tabs .dt, #week button')).filter(function (b) {
      var r = b.getBoundingClientRect();
      return e.clientX >= r.left && e.clientX < r.right && e.clientY >= r.top && e.clientY < r.bottom;
    })[0];
  }
  document.addEventListener('pointerdown', function (e) {
    if (!e.isPrimary) { return; }
    taken = false;
    press = moving && e.button === 0 ? { id: e.pointerId, x: e.clientX, y: e.clientY } : null;
  }, true);
  document.addEventListener('pointercancel', function () { press = null; }, true);
  document.addEventListener('pointerup', function (e) {
    var from = press;
    press = null;
    if (!from || from.id !== e.pointerId || dragged || Math.max(Math.abs(e.clientX - from.x), Math.abs(e.clientY - from.y)) >= 8) { return; }
    if (!barButton(e)) { return; }
    if (moving) { moving.draw(); }
    var hit = barButton(e);
    if (hit) { hit.click(); }
    taken = true;
  }, true);
  document.addEventListener('click', function (e) {
    if (taken && e.isTrusted && e.detail) { taken = false; e.preventDefault(); e.stopPropagation(); return; }
    if (moving && e.target.closest('#tabs, #week')) { moving.draw(); }
  }, true);
  function swap(dir, update) {
    if (moving) { moving.draw(); }
    if (!dir) { update(); return; }
    if (!SMOOTH || !document.startViewTransition) {
      // Taking and dropping the pictures blanked the whole page for a frame on a tablet, so there the new screen is drawn
      // at once into the page that is there and slides the last bit into place, never starting from nothing.
      update();
      paintMove($('page'), stillPlease() ? [{ show: .4 }, { show: 1 }] : [{ show: .4, x: 16 * dir }, { show: 1, x: 0 }], { duration: QUICK, easing: EASE });
      return;
    }
    if (moving) {
      // A second switch does not wait for new pictures (that can take a second or more): it shows at once, fading in.
      moving.stop();
      update();
      paintMove($('page'), [{ show: 0 }, { show: 1 }], { duration: QUICK, easing: EASE });
      return;
    }
    var dx = stillPlease() ? 0 : 24 * dir;
    var page = $('page');
    try {
      txRules.textContent = '::view-transition-old(tx-page){--dx:' + (-dx) + 'px;animation:care-tx-out ' + LEAVE + 'ms ' + EASE_OUT + ' both}'
        + '::view-transition-new(tx-page){--dx:' + dx + 'px;animation:care-tx-in ' + MOVE + 'ms ' + EASE + ' both}';
      page.style.viewTransitionName = 'tx-page';
      // Drawing the new screen holds everything for a moment, so the bar's highlight sets off once it is there.
      pillWait = true;
      var drawn = false, change = null;
      var mine = moving = {
        draw: function () { if (!drawn) { drawn = true; update(); } },
        stop: function () { over(); if (change) { change.skipTransition(); } }
      };
      var over = function () {
        if (moving !== mine) { return; }
        moving = null;
        pillWait = false;
        txRules.textContent = '';
        page.style.viewTransitionName = '';
      };
      var settle = function () { if (moving === mine) { pillWait = false; if (pillOn !== tab) { pillGo(true); } } };
      change = document.startViewTransition(mine.draw);
      change.ready.then(function () { requestAnimationFrame(settle); }, settle);
      change.finished.finally(function () { settle(); over(); });
    } catch (e) { moving = null; pillWait = false; page.style.viewTransitionName = ''; update(); }
  }
  function sign(n) { return n > 0 ? 1 : n < 0 ? -1 : 0; }
  function tabDir(id) { return sign(TABS.map(function (t) { return t.id; }).indexOf(id) - TABS.map(function (t) { return t.id; }).indexOf(tab)); }
  function dayDir(date) { return date > chosen ? 1 : date < chosen ? -1 : 0; }

  // Another section is opened where it was left; a tap on the open section takes it back to its start.
  function setTab(id) {
    if (editing) { problem(null); }
    var back = id !== tab && parked[id];
    if (id !== tab) { park(); }
    delete parked[id];
    tab = id;
    editing = back ? back.editing : null;
    listing = back ? back.listing : null;
    history.replaceState(null, '', id === 'today' ? location.pathname : '#' + id);
    render();
    $('page').scrollTop = 0;
  }

  // ── Today ──

  // The moment to look at now: bedtime from nine in the evening until the day ends at six, else the first one with something left.
  function nowMoment(day) {
    if (chosen !== data.today) { return null; }
    var h = new Date().getHours();
    if (h >= 21 || h < DAY_STARTS) { return 'bed'; }
    for (var i = 0; i < data.routine.moments.length; i++) {
      var m = data.routine.moments[i].id;
      var left = day.due.some(function (id) { return data.steps[id].moment === m && !data.steps[id].optional && !data.done[chosen + '|' + id]
        && !data.skipped[chosen + '|' + id]; });
      if (left) { return m; }
    }
    return null;
  }

  function renderToday(page) {
    var day = data.dayMap[chosen];
    if (chosen === data.today && required(day).length) {
      var top = page.appendChild(hero(day));
      if (top.enter) { top.enter(); }
    } else { page.appendChild(dayHead(day)); }

    if (chosen === data.today && data.weather) { page.appendChild(weatherTip(data.weather)); }
    if (!day) { page.appendChild(el('p', 'empty', 'Nothing.')); return; }
    if (chosen > addDays(data.today, 1)) {
      page.appendChild(el('p', 'empty', 'Upcoming.'));
    }

    var now = nowMoment(day);
    var groups = held && held.day === chosen ? held.groups : layout(day);
    var named = {};
    groups.forEach(function (g) {
      var m = data.routine.moments.filter(function (x) { return x.id === g.moment; })[0] || { id: null, name: 'Other' };
      var section = el('section', 'moment');
      section.dataset.group = g.key;
      var h = el('h2', null, m.name);
      // 'now' goes on the first group of the moment: the one still to do, if there is one.
      if (m.id === now && !named[m.id]) { h.appendChild(el('span', 'aside', 'Now')); }
      named[m.id] = true;
      section.appendChild(h);
      var list = el('div', 'list rows');
      g.ids.forEach(function (id) { list.appendChild(stepCard(data.steps[id], m.name)); });
      section.appendChild(list);
      page.appendChild(section);
    });
    // At the weekend, the check-in questions still open this week sit at the end of today's list; each one
    // answered leaves, and the section goes once all are done (the Check-in tab keeps them all to change).
    // Like a tick, an answer does not pull the next card up under the finger: the cards hold their places for a
    // moment after each answer, then the answered ones fade and the rest glide up.
    if (chosen === data.today && (heldQs ? heldQs.length : needsCheckin())) {
      var open = unanswered(), checkin = el('section', 'moment');
      var shown = heldQs ? data.routine.questions.filter(function (q) { return heldQs.indexOf(q.id) >= 0; }) : open;
      checkin.dataset.group = 'checkin';
      var head = el('h2', null, 'Check-in');
      if (open.length) { head.appendChild(el('span', 'hcount', open.length + ' left')); }
      checkin.appendChild(head);
      var qs = el('div', 'list');
      shown.forEach(function (q) { qs.appendChild(questionCard(q, monday(data.today), holdCheckin)); });
      checkin.appendChild(qs);
      page.appendChild(checkin);
    }
    if (chosen <= addDays(data.today, 1)) { page.appendChild(addCard(day)); }
  }

  // Cold or windy today: the sign for it, the day's low and high, and what to do. (A copy saved on the phone before
  // this came as one sentence; that is shown as it is.)
  var SNOW_ICON = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3v18M4.2 7.5l15.6 9M4.2 16.5l15.6-9"/><path d="M9.5 4.5 12 6.5l2.5-2M9.5 19.5 12 17.5l2.5 2M4 10.6l3.1-.6-.9-3M20 13.4l-3.1.6.9 3M4 13.4l3.1.6-.9 3M20 10.6l-3.1-.6.9-3"/></svg>';
  var WIND_ICON = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 9h11.5a2.5 2.5 0 1 0-2.4-3.2"/><path d="M3 13h15.5a2.5 2.5 0 1 1-2.4 3.2"/><path d="M3 17h7"/></svg>';
  function weatherTip(w) {
    if (typeof w === 'string') { return el('div', 'notice calm', w); }
    var box = el('div', 'notice calm wx');
    var sign = el('span', 'wxicon');
    sign.innerHTML = w.cold ? SNOW_ICON : WIND_ICON;
    sign.setAttribute('role', 'img');
    sign.setAttribute('aria-label', w.cold && w.windy ? 'Cold and windy' : w.cold ? 'Cold' : 'Windy');
    box.appendChild(sign);
    var deg = function (n) { return (n < 0 ? '\u2212' + (-n) : String(n)) + '\u00b0'; };
    var temp = el('span', 'wxtemp', deg(w.min) + (w.max !== w.min ? ' / ' + deg(w.max) : ''));
    temp.setAttribute('aria-label', 'Low ' + w.min + ', high ' + w.max + ' degrees');
    box.appendChild(temp);
    if (w.cold && w.windy) {
      var gust = el('span', 'wxicon');
      gust.innerHTML = WIND_ICON;
      gust.setAttribute('aria-hidden', 'true');
      box.appendChild(gust);
    }
    if (w.say) { box.appendChild(el('span', 'wxsay', w.say.charAt(0).toUpperCase() + w.say.slice(1))); }
    return box;
  }

  // Today at a glance: how many steps are left, in a ring that fills, and the one to do next with a big Done
  // button, so the most common thing in the app is one tap at the top of the screen. The next step is the first
  // one still open in the moment marked Now (at bedtime, the night cream rather than a morning step left over), else the
  // earliest one still open. Optional steps don't count in the ring, but once the counted ones are dealt with an
  // optional one still open is offered next, so the card never says All done over a step still to do. The ring
  // fills with what was done, as the week's rings do: a skipped step leaves it short, and the card then says
  // Nothing left and which counted steps were skipped (by name, up to two) rather than All done.
  function hero(day) {
    var t = data.today;
    var all = required(day);
    var open = function (id) { return !data.done[t + '|' + id] && !isSkipped(t, id); };
    var left = all.filter(open);
    var next = null;
    var now = nowMoment(day);
    var groups = layout(day);
    // A reminder just tapped: its step, while it is still to do today.
    var missed = all.filter(function (id) { return isSkipped(t, id); });
    var skipped = missed.length;
    var done = all.length - left.length - skipped;
    var pick = function (counted) {
      groups.filter(function (g) { return g.moment === now; }).concat(groups).some(function (g) {
        next = g.ids.filter(function (id) { return (!counted || !data.steps[id].optional) && open(id); })[0] || null;
        return !!next;
      });
    };
    if (focus && data.steps[focus] && day.due.indexOf(focus) >= 0 && open(focus)) { next = focus; } else {
      pick(true);
      if (!next) { pick(false); }
    }
    var s = next && data.steps[next];
    var box = el('div', 'hero' + (s ? ' ' + areaClass(s.area) : '') + (done === all.length ? ' full' : ''));
    var ring = el('div', 'bigring');
    ring.style.setProperty('--p', done / all.length);
    ring.setAttribute('role', 'img');
    ring.setAttribute('aria-label', left.length ? left.length + ' of ' + all.length + ' left'
      : done === all.length ? 'All done' : done + ' of ' + all.length + ' done');
    if (left.length) {
      ring.appendChild(el('b', null, String(left.length)));
      ring.appendChild(el('span', null, 'left'));
    } else if (skipped) {
      ring.appendChild(el('b', null, String(done)));
      ring.appendChild(el('span', null, 'of ' + all.length));
    }
    box.appendChild(ring);
    var what = el('div', 'what');
    if (s) {
      what.appendChild(el('div', 'next', s.title));
      // Its body part, and Skip: not today (no product, or just not now), as often needed as Done.
      var line = el('div', 'sub');
      var area = data.areas[s.area];
      if (area) { line.appendChild(el('span', 'area', area.name)); }
      line.appendChild(button('btn small heroskip', 'Skip', 'Skip ' + s.title + ' today', function () { heroDid(s, false); }));
      what.appendChild(line);
    } else if (skipped) {
      what.appendChild(el('div', 'next', 'Nothing left'));
      // Name what was missed, so the line matches the cards: a bare count left out the optional steps also shown as
      // Skipped (Water, a bedtime brush), and "1 skipped" sat over three Skipped cards. Optional steps don't count.
      var names = missed.map(function (id) { return data.steps[id].title; });
      var named = names.length <= 2 && names[0] !== names[1];
      what.appendChild(el('div', 'sub', (named ? names.join(' and ') : skipped) + ' skipped'));
    } else {
      what.appendChild(el('div', 'next', 'All done'));
    }
    box.appendChild(what);
    if (s) {
      var go = button('herodone', null, 'Done: ' + s.title, function () { heroDid(s, true); });
      go.appendChild(el('span', 'mark'));
      box.appendChild(go);
    }
    // A new step in the card (the last one was ticked, or the moment moved on): its name slides up into place, so the
    // change is seen rather than a word swapped in place. The count and the button stay put. Less motion: a fade.
    var shown = s ? s.id : 'all';
    if (lastHero !== null && lastHero !== shown) {
      box.enter = function () {
        paintMove(what, stillPlease() ? [{ show: 0 }, { show: 1 }] : [{ show: 0, y: 8 }, { show: 1, y: 0 }],
          { duration: MOVE, easing: EASE });
      };
    }
    lastHero = shown;
    return box;
  }
  var lastHero = null;

  // Done or Skip on the Next card: the step leaves the card at once.
  function heroDid(s, done) {
    var t = data.today, key = t + '|' + s.id;
    focus = null;
    holdOrder();
    if (done) { data.done[key] = true; delete data.skipped[key]; } else { data.skipped[key] = true; }
    clearReminder(s.id);
    glide(render);
    if (done) { send('PUT', '/api/ticks', { date: t, step: s.id, done: true }); }
    else { send('PUT', '/api/skips', { date: t, step: s.id, skipped: true }); }
  }

  function dayHead(day) {
    var head = el('div', 'dayhead');
    var when = chosen === data.today ? 'Today' : chosen === addDays(data.today, 1) ? 'Tomorrow'
      : chosen === addDays(data.today, -1) ? 'Yesterday' : LONG_DAYS[weekday(chosen)];
    var w = el('span', 'when', when);
    w.appendChild(el('span', 'date', dayMonth(chosen)));
    head.appendChild(w);
    if (day) {
      var total = required(day).length;
      // The day's progress: a small ring that fills as steps are done, and the count beside it.
      var done = doneCount(chosen);
      var count = el('span', 'count' + (total && done >= total ? ' all' : ''));
      count.style.setProperty('--p', total ? Math.min(done / total, 1) : 0);
      count.appendChild(el('span', 'ring'));
      count.appendChild(document.createTextNode(done + ' of ' + total + ' done'));
      head.appendChild(count);
    }
    return head;
  }

  // The last card of the day: opens a list of the steps that fall on other days, or on no fixed day at all
  // (shampoo when needed), to put one on this day too. Steps tied to set dates (the four-week check) stay out.
  function addCard(day) {
    var more = data.routine.steps.filter(function (s) {
      var weekly = s.days && Object.keys(s.days).length, dated = s.on && s.on.length;
      return (weekly || !dated) && !ended(s, day.date) && day.due.indexOf(s.id) < 0;
    });
    var card = el('div', 'card addcard' + (picking ? ' open' : ''));
    var row = el('div', 'row');
    row.appendChild(el('span', 'plus'));
    row.appendChild(el('div', 'grow title', 'Add a step'));
    row.addEventListener('click', function () {
      glide(function () { picking = !picking; render(); });
      // The plus turns into a cross, and back.
      var plus = document.querySelector('#page .addcard:not(.leaving) .plus');
      if (plus && !stillPlease()) { plus.animate([{ '--turn': picking ? '0deg' : '45deg' }, { '--turn': picking ? '45deg' : '0deg' }], { duration: MOVE, easing: EASE }); }
    });
    card.appendChild(row);
    if (picking) {
      var list = el('div', 'detail picks');
      if (!more.length) { list.appendChild(el('p', null, 'Every step is on this day already.')); }
      more.forEach(function (s) {
        var area = data.areas[s.area];
        var b = button('pick ' + areaClass(s.area), null, 'Add ' + s.title, function () {
          b.disabled = true;
          picking = false;
          held = null;
          clearTimeout(holdTimer);
          send('PUT', '/api/added', { date: chosen, step: s.id, added: true, done: addedDone(s, day) });
        });
        b.appendChild(el('span', 'dot'));
        b.appendChild(el('span', 'pt', s.title));
        if (area) { b.appendChild(el('span', 'area', area.name)); }
        list.appendChild(b);
      });
      card.appendChild(list);
    }
    return card;
  }

  // Whether a step added to a day comes ticked. A day gone by: yes, it was added because it was done. A day to come:
  // no. Today: only when its moment has already happened, which a step of that moment ticked today shows; else it
  // is added to be done (shampoo added for a shower still to come, with the plain-water rinse skipped for it).
  function addedDone(s, day) {
    var t = data.today;
    if (day.date !== t) { return day.date < t; }
    return day.due.some(function (id) { return data.steps[id].moment === s.moment && !!data.done[t + '|' + id]; });
  }

  // Each moment splits into the steps still to do and the ones done, under the same heading; every
  // group still to do comes first, then the done ones, each half in the day's order.
  function layout(day) {
    var todo = [], done = [];
    data.routine.moments.forEach(function (m) {
      var ids = day.due.filter(function (id) { return data.steps[id].moment === m.id; });
      // Skipped steps are out of the way too, so they sit with the done ones.
      var isDone = function (id) { return !!data.done[chosen + '|' + id] || isSkipped(chosen, id); };
      var open = ids.filter(function (id) { return !isDone(id); });
      var shut = ids.filter(isDone);
      if (open.length) { todo.push({ key: m.id, moment: m.id, ids: open }); }
      if (shut.length) { done.push({ key: m.id + ':done', moment: m.id, ids: shut }); }
    });
    var known = data.routine.moments.map(function (m) { return m.id; });
    var rest = day.due.filter(function (id) { return known.indexOf(data.steps[id].moment) < 0; });
    if (rest.length) { todo.push({ key: 'other', moment: null, ids: rest }); }
    return todo.concat(done);
  }

  // Today's check-in cards as shown, held for a moment after each answer (each new answer restarts the wait).
  var heldQs = null, qTimer = null;
  function holdCheckin() {
    if (!heldQs) {
      heldQs = [].map.call(document.querySelectorAll('#page section[data-group=checkin] .card[data-question]'),
        function (c) { return c.dataset.question; });
    }
    clearTimeout(qTimer);
    qTimer = setTimeout(function () {
      var mon = monday(data.today), still = stillPlease();
      var going = [].filter.call(document.querySelectorAll('#page section[data-group=checkin] .card[data-question]'),
        function (c) { return score(mon, c.dataset.question) !== null; });
      var settle = function () { glide(function () { heldQs = null; render(); }); };
      if (still || !going.length) { settle(); return; }
      going.forEach(function (c) { paintMove(c, [{ show: 1 }, { show: 0 }], { duration: LEAVE, easing: EASE_OUT, fill: 'forwards' }); });
      setTimeout(settle, LEAVE);
    }, 1200);
  }

  function holdOrder() {
    if (!held) { held = { day: chosen, groups: layout(data.dayMap[chosen]) }; }
    clearTimeout(holdTimer);
    holdTimer = setTimeout(function () {
      // Headings and cards slide from where they were to where they now are.
      glide(function () { held = null; render(); });
    }, 1200);
  }

  function stepCard(s, when) {
    var key = chosen + '|' + s.id;
    var done = !!data.done[key];
    var skipped = !done && isSkipped(chosen, s.id);
    var autoSkipped = skipped && !data.skipped[key];
    var card = el('div', 'card ' + areaClass(s.area) + (done ? ' done' : '') + (skipped ? ' skipped' : '')
      + (open[s.id] ? ' open' : ''));
    card.dataset.step = s.id;
    var row = el('div', 'row');
    var tick = button('tick' + (done ? ' on' : ''), null, done ? 'Not done' : 'Done', function () {
      holdOrder();
      data.done[key] = !done;   // shows at once; the answer from the server confirms it
      if (!done) { delete data.skipped[key]; clearReminder(s.id); }
      // A ticked step folds up too, like a skipped one.
      glide(function () { if (!done) { delete open[s.id]; } render(); });
      send('PUT', '/api/ticks', { date: chosen, step: s.id, done: !done });
    });
    tick.disabled = chosen > addDays(data.today, 1);
    row.appendChild(tick);
    var bell = bellButton(s, done || skipped);
    var grow = el('div', 'grow');
    grow.appendChild(el('div', 'title', s.title));
    var sub = el('div', 'sub');
    var area = data.areas[s.area];
    if (skipped) { sub.appendChild(el('span', 'skip-tag', 'Skipped')); }
    else if (area) { sub.appendChild(el('span', 'area', area.name)); }
    grow.appendChild(sub);
    // One card open at a time: opening one folds up the one that was open.
    grow.addEventListener('click', function () {
      glide(function () { var was = open[s.id]; open = {}; if (!was) { open[s.id] = true; } render(); });
    });
    row.appendChild(grow);
    if (s.minutes) { row.appendChild(el('span', 'mins', s.minutes)); }
    if (bell) { row.appendChild(bell); }
    card.appendChild(row);
    if (open[s.id]) {
      var detail = el('div', 'detail');
      detail.appendChild(el('p', null, s.how));
      if (s.progress) { detail.appendChild(progress()); }
      var p = s.product && data.products[s.product];
      if (p) { detail.appendChild(productLine(p)); }
      // Skip: left out on purpose today (no product, or just not today). A done step is unticked first.
      // A step added by hand is taken off the day instead.
      var actions = el('div', 'actions');
      if (data.added[key] && !tick.disabled) {
        actions.appendChild(button('btn small', 'Remove', 'Take it off this day', function () {
          held = null;
          clearTimeout(holdTimer);
          delete open[s.id];
          send('PUT', '/api/added', { date: chosen, step: s.id, added: false });
        }));
      } else if (!done && !autoSkipped && !tick.disabled) {
        actions.appendChild(button('btn small', skipped ? 'Undo skip' : 'Skip', null, function () {
          holdOrder();
          if (skipped) { delete data.skipped[key]; } else { data.skipped[key] = true; clearReminder(s.id); }
          // A skipped step is dealt with: its card folds up rather than staying open at the bottom.
          glide(function () { if (!skipped) { delete open[s.id]; } render(); });
          send('PUT', '/api/skips', { date: chosen, step: s.id, skipped: !skipped });
        }));
      }
      if (actions.children.length) { detail.appendChild(actions); }
      card.appendChild(detail);
    }
    return card;
  }

  // The product a step uses, as its own row: what it is on the left, the Cart button on the right.
  function productLine(p) {
    var line = el('div', 'product');
    var what = el('div', 'pwhat');
    what.appendChild(el('div', 'pnm', p.name));
    if (p.detail || p.shop) { what.appendChild(facts('pmore', [p.detail, p.shop])); }
    line.appendChild(what);
    line.appendChild(cartButton(p));
    return line;
  }

  function have(p) { return p.have || bought[p.id]; }

  var CART_ADD_ICON = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 4h2.2l2.1 10.2a1.6 1.6 0 0 0 1.6 1.3h8.4a1.6 1.6 0 0 0 1.6-1.2L20.4 9"/><path d="M14.5 3.5v6M11.5 6.5h6"/><circle cx="9.5" cy="19.5" r="1.5"/><circle cx="17" cy="19.5" r="1.5"/></svg>';
  var CART_ICON = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 4h2.2l2.1 10.2a1.6 1.6 0 0 0 1.6 1.3h8.4a1.6 1.6 0 0 0 1.6-1.2L20.6 8H6.4"/><circle cx="9.5" cy="19.5" r="1.5"/><circle cx="17" cy="19.5" r="1.5"/></svg>';

  // A quiet button: "Running low" for what is at home, "Add to Cart" for what is still to buy. In the
  // Products list, what is at home gets just the trolley (quiet): a row of the same words on every product was noise.
  function cartButton(p, quiet) {
    if (carted[p.id]) { return el('span', 'cartbtn done', '✓ In Cart'); }
    quiet = quiet && have(p);
    var b = button('cartbtn' + (quiet ? ' quiet' : ''), null, quiet ? 'Running low: put ' + p.name + ' on Cart’s ' + data.cartList + ' list'
      : 'Put it on Cart’s ' + data.cartList + ' list', function () {
        b.disabled = true;
        label.textContent = quiet ? '' : 'Adding…';
        send('POST', '/api/cart', { product: p.id }).then(function (answer) {
          if (answer && answer.added) { carted[p.id] = true; }
          render();
        });
      });
    b.innerHTML = quiet ? CART_ADD_ICON : CART_ICON;
    var label = el('span', null, quiet ? '' : have(p) ? 'Running low' : 'Add to Cart');
    b.appendChild(label);
    return b;
  }

  // ── Plan: the week, in either phase ──

  // A step taken only for a while has a last day; after it the step is gone from the routine.
  function ended(s, date) { return !!s.until && s.until < date; }

  function renderPlan(page) {
    var today = data.dayMap[data.today];
    if (!planPhase) { planPhase = today ? today.phase : data.routine.phases[0].id; }
    var sw = el('div', 'switch phases');
    data.routine.phases.forEach(function (p) {
      sw.appendChild(button('tab' + (p.id === planPhase ? ' on' : ''), p.name, null,
        function () {
          var ids = data.routine.phases.map(function (x) { return x.id; });
          swap(sign(ids.indexOf(p.id) - ids.indexOf(planPhase)), function () { planPhase = p.id; render(); });
        }));
    });
    page.appendChild(sw);
    var phase = phaseOf(planPhase);
    var about = el('div', 'phaseabout');
    about.appendChild(el('p', 'empty', phase.about || ''));
    about.appendChild(button('btn small', 'Change', 'Change ' + phase.name, function () { edit('phases', phase); }));
    page.appendChild(about);

    var daily = [], needed = [], turns = {};
    var byDay = [[], [], [], [], [], [], []];
    data.routine.steps.forEach(function (s) {
      var days = (s.days || {})[planPhase];
      // Steps that take turns (the shampoos) and those on their wash or rest days: by group, not by weekday.
      var group = turnGroup(s);
      if (group && !ended(s, data.today)) {
        (turns[group] = turns[group] || { take: [], wash: [], rest: [] })[s.turns ? 'take' : s.withTurns ? 'wash' : 'rest'].push(s);
        return;
      }
      // No weekdays in any phase and no set dates: a step put on a day by hand, when needed.
      if (!(s.days && Object.keys(s.days).length) && !(s.on && s.on.length) && !ended(s, data.today)) {
        needed.push(s);
        return;
      }
      if (!days || !days.length || ended(s, data.today)) { return; }
      if (days.length === 7) { daily.push(s); return; }
      days.forEach(function (d) { byDay[d - 1].push(s); });
    });

    // Only the days with something on top of the everyday steps.
    var list = el('div', 'list rows plan');
    var isNow = today && today.phase === planPhase;
    byDay.forEach(function (steps, i) {
      var real = steps.filter(function (s) { return !s.optional; });
      if (!real.length) { return; }
      var card = el('div', 'card' + (isNow && weekday(data.today) === i ? ' now' : ''));
      card.appendChild(el('div', 'dname', LONG_DAYS[i]));
      var items = el('div', 'items');
      // Each step a small chip in its body part's colour.
      // Each one opens the step to change it.
      real.forEach(function (s) {
        items.appendChild(button('chip ' + areaClass(s.area), s.title, 'Change ' + s.title, function () { edit('steps', s); }));
      });
      card.appendChild(items);
      list.appendChild(card);
    });
    if (list.children.length) {
      page.appendChild(el('h2', null, 'On some days'));
      page.appendChild(list);
    }

    Object.keys(turns).forEach(function (g) {
      var t = turns[g];
      page.appendChild(el('h2', null, g));
      // Each card says its place: which turn, every wash, or the rest days between.
      var take = el('div', 'list rows');
      t.take.forEach(function (s, i) { take.appendChild(planCard(s, 'Turn ' + (i + 1))); });
      t.wash.forEach(function (s) { take.appendChild(planCard(s, 'Every wash')); });
      t.rest.forEach(function (s) { take.appendChild(planCard(s, 'Rest days')); });
      page.appendChild(take);
    });

    page.appendChild(el('h2', null, 'Every day'));
    var every = el('div', 'list rows');
    daily.forEach(function (s) { every.appendChild(planCard(s)); });
    page.appendChild(every);
    if (needed.length) {
      page.appendChild(el('h2', null, 'When needed'));
      var whenNeeded = el('div', 'list rows');
      needed.forEach(function (s) { whenNeeded.appendChild(planCard(s)); });
      page.appendChild(whenNeeded);
    }
    page.appendChild(button('btn newbtn', 'New step', null, function () { edit('steps', null); }));
    setup(page);
  }

  function turnGroup(s) { return (s.turns || s.withTurns || s.betweenTurns || '').trim(); }

  // A step as a card on Plan: its name and when in the day, opening it to change it.
  function planCard(s, place) {
    var card = el('div', 'card spot ' + areaClass(s.area));
    var grow = el('div', 'grow');
    grow.appendChild(el('div', 'title', s.title));
    var sub = el('div', 'sub');
    var m = data.routine.moments.filter(function (x) { return x.id === s.moment; })[0];
    // Just when (or its place among steps taking turns); the dot's colour already says which body part.
    if (place || m) { sub.appendChild(el('span', 'area', place || m.name)); }
    if (s.until) { sub.appendChild(endChip(s.until)); }
    grow.appendChild(sub);
    grow.setAttribute('role', 'button');
    grow.tabIndex = 0;
    grow.addEventListener('click', function () { edit('steps', s); });
    card.appendChild(grow);
    return card;
  }

  function endChip(until) {
    var c = el('span', 'endchip');
    c.innerHTML = '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="3.5" y="5" width="17" height="15.5" rx="3.5"/><path d="M3.5 10h17M8.5 3v4M15.5 3v4"/></svg>';
    c.appendChild(document.createTextNode('Until ' + dayMonth(until)));
    c.title = 'The last day of this step';
    return c;
  }

  // ── Changing the routine: one editor for every kind of item, built from the server's description of it ──
  // A step changes from today onward, so the days before keep what they had.

  function kindOf(id) { return data.kinds.filter(function (k) { return k.id === id; })[0]; }

  function itemsOf(kind) {
    var items = data.routine[kind.id] || [];
    return kind.versioned ? items.filter(function (s) { return !ended(s, data.today); }) : items;
  }

  function nameOf(kind, item) { return (kind.label && item[kind.label]) || item.id; }

  // Open an item to change it, or a new one (item null), or the kind's one item.
  function edit(kindId, item) {
    var kind = kindOf(kindId);
    var it = kind.single ? data.routine[kindId] : item;
    var draft = it ? JSON.parse(JSON.stringify(it)) : {};
    kind.fields.forEach(function (f) {
      if (f.type === 'DAYS') {
        var days = draft[f.key] || {};
        draft[f.key] = {};
        data.routine.phases.forEach(function (p) { draft[f.key][p.id] = (days[p.id] || []).slice(); });
      }
      // A new item starts on the first choice of what it can't be without.
      if (!it && f.required && f.type === 'REF' && data.routine[f.ref].length) { draft[f.key] = data.routine[f.ref][0].id; }
      if (!it && f.required && f.choices && f.choices.length) { draft[f.key] = f.choices[0]; }
    });
    swap(1, function () {
      editing = { kind: kindId, id: it && !kind.single ? it.id : null, draft: draft, sure: false };
      render();
      $('page').scrollTop = 0;
    });
  }

  // Leaving the editor takes its refusal notice ("Name is needed.") along; it is about a form no longer there.
  function stopEditing() { swap(-1, function () { editing = null; problem(null); render(); }); }

  function showList(kindId) {
    if (kindOf(kindId).single) { edit(kindId, null); return; }
    swap(1, function () { listing = kindId; render(); });
    $('page').scrollTop = 0;
  }

  function textInput(tag, value, max, onInput) {
    var i = el(tag, 'ein');
    if (tag === 'input') { i.type = 'text'; }
    i.value = value === undefined || value === null ? '' : value;
    if (max) { i.maxLength = max; }
    i.addEventListener('input', function () { onInput(i.value); });
    return i;
  }

  // A row of buttons, one per choice; the chosen one lit. Tapping the chosen one of an optional field clears it.
  function choices(list, now, optional, set) {
    var row = el('div', 'switch'), all = [];
    var light = function (b, on) { b.classList.toggle('on', on); b.setAttribute('aria-pressed', on ? 'true' : 'false'); };
    list.forEach(function (c) {
      var b = button('tab' + (c.cls ? ' ' + c.cls : ''), c.name, c.title || null, function () {
        now = c.id === now && optional ? null : c.id;
        set(now);
        list.forEach(function (x, i) { light(all[i], x.id === now); });
        tintForm();
      });
      light(b, c.id === now);
      all.push(b);
      row.appendChild(b);
    });
    return row;
  }
  // The form wears its body part's colour, or its own.
  function formTint(draft) { return draft.colour ? 'c-' + draft.colour : draft.area ? areaClass(draft.area) : ''; }
  function tintForm() {
    var form = document.querySelector('#page .editor');
    if (form && editing) { form.className = 'card editor ' + formTint(editing.draft); }
  }

  // A date or time input with a way to empty it again.
  function clearable(input, value, optional, set) {
    var row = el('div', 'erow');
    row.appendChild(input);
    if (optional && value) { row.appendChild(button('btn small', 'Clear', null, function () { set(null); render(); })); }
    return row;
  }

  function fieldInput(kind, f, draft) {
    var v = draft[f.key];
    var set = function (x) { draft[f.key] = x; };
    var yesterday = addDays(data.today, -1);
    switch (f.type) {
      case 'TEXT': return textInput('input', v, f.max, set);
      case 'LONG': {
        var t = textInput('textarea', v, f.max, set);
        t.rows = 4;
        return t;
      }
      case 'NUMBER': {
        var n = el('input', 'ein');
        n.type = 'number';
        n.inputMode = 'decimal';
        n.value = v === undefined || v === null ? '' : v;
        n.addEventListener('input', function () { set(n.value === '' ? null : Number(n.value)); });
        return n;
      }
      case 'BOOL': {
        var on = !!v;
        var b = button('toggle' + (on ? ' on' : ''), null, f.name, function () {
          on = !on;
          set(on);
          b.classList.toggle('on', on);
          b.setAttribute('aria-checked', on ? 'true' : 'false');
        });
        b.setAttribute('role', 'switch');
        b.setAttribute('aria-checked', on ? 'true' : 'false');
        b.appendChild(el('span', 'knob'));
        return b;
      }
      case 'DATE':
      case 'TIME': {
        var d = el('input', 'ein');
        d.type = f.type === 'DATE' ? 'date' : 'time';
        d.value = v || '';
        if (f.type === 'DATE' && f.fromYesterday) { d.min = yesterday; }
        d.addEventListener('change', function () { set(d.value || null); render(); });
        return clearable(d, v, !f.required, set);
      }
      case 'DATES': {
        var list = (v || []).slice().sort();
        var box = el('div', 'edates');
        list.forEach(function (day) {
          box.appendChild(button('datechip', dayMonth(day) + ' ×', 'Take ' + dayMonth(day) + ' off', function () {
            set(list.filter(function (x) { return x !== day; }));
            render();
          }));
        });
        var add = el('input', 'ein');
        add.type = 'date';
        add.setAttribute('aria-label', 'Add a day');
        add.addEventListener('change', function () {
          if (add.value && list.indexOf(add.value) < 0) { set(list.concat([add.value])); }
          render();
        });
        box.appendChild(add);
        return box;
      }
      case 'DAYS': {
        var all = el('div', 'efield');
        data.routine.phases.forEach(function (p) {
          var days = v[p.id];
          all.appendChild(el('span', 'esub', p.name));
          var row = el('div', 'dpicks');
          DAY_NAMES.forEach(function (name, i) {
            var on = days.indexOf(i + 1) >= 0;
            var b = button('dpick' + (on ? ' on' : ''), name, LONG_DAYS[i] + ', ' + p.name.toLowerCase(), function () {
              if (on) { days.splice(days.indexOf(i + 1), 1); } else { days.push(i + 1); }
              on = !on;
              b.classList.toggle('on', on);
              b.setAttribute('aria-pressed', on ? 'true' : 'false');
            });
            b.setAttribute('aria-pressed', on ? 'true' : 'false');
            row.appendChild(b);
          });
          all.appendChild(row);
        });
        return all;
      }
      case 'REF': {
        var target = kindOf(f.ref);
        var items = data.routine[f.ref] || [];
        // A long list (the products) is a menu; a short one a row of buttons.
        if (items.length > 8) {
          var s = el('select', 'ein');
          if (!f.required || !v) { s.appendChild(new Option('None', '')); }
          items.forEach(function (x) { s.appendChild(new Option(nameOf(target, x), x.id)); });
          s.value = v || '';
          s.addEventListener('change', function () { set(s.value || null); render(); });
          return s;
        }
        return choices(items.map(function (x) {
          return { id: x.id, name: nameOf(target, x), cls: x.colour ? 'c-' + x.colour : null };
        }), v, !f.required, set);
      }
      case 'COLOUR':
        return choices(f.choices.map(function (c) {
          return { id: c, name: '', cls: 'swatch c-' + c, title: c };
        }), v, !f.required, set);
      case 'CHOICE':
        return choices(f.choices.map(function (c) { return { id: c, name: c }; }), v, !f.required, set);
    }
    return el('span');
  }

  function renderEditor(page) {
    var kind = kindOf(editing.kind);
    var draft = editing.draft;
    var head = el('div', 'edithead');
    head.appendChild(button('nav', '‹', 'Back', stopEditing));
    head.appendChild(el('h2', null, kind.single ? kind.name : editing.id ? 'Change ' + nameOf(kind, draft) : 'New ' + kind.one));
    page.appendChild(head);
    var form = el('div', 'card editor ' + formTint(draft));
    kind.fields.forEach(function (f) {
      var input = fieldInput(kind, f, draft);
      var box = el(f.type === 'TEXT' || f.type === 'LONG' || f.type === 'NUMBER' ? 'label' : 'div', 'efield' + (f.type === 'BOOL' ? ' ebool' : ''));
      box.appendChild(el('span', 'elabel', f.name));
      box.appendChild(input);
      // A date, a time or a menu sits in a plain box (a label would also catch taps on its Clear button), so it is
      // named on its own: VoiceOver read them as just "date picker" or "pop-up button".
      if (box.tagName !== 'LABEL') {
        var bare = input.matches('input, select') ? input : input.querySelector(':scope > input, :scope > select');
        if (bare && !bare.hasAttribute('aria-label')) { bare.setAttribute('aria-label', f.name); }
      }
      if (f.hint) { box.appendChild(el('span', 'ehint', f.hint)); }
      form.appendChild(box);
    });

    var actions = el('div', 'askbtns');
    // One tap is one save: while it is on its way the buttons rest, or a second tap on a new item made a second one.
    var rest = function (b, text) {
      editing.busy = true;
      b.textContent = text;
      actions.querySelectorAll('button').forEach(function (x) { x.disabled = true; });
    };
    var mine = editing;
    var back = function () { mine.busy = false; if (editing === mine) { render(); } };
    // Saved while its section was left: it is done, so it is not brought back.
    var saved = function () {
      if (editing === mine) { stopEditing(); return; }
      Object.keys(parked).forEach(function (k) { if (parked[k].editing === mine) { parked[k].editing = null; } });
    };
    actions.appendChild(button('btn save', 'Save', kind.versioned ? 'Save, from today onward' : 'Save', function (ev) {
      if (editing.busy) { return; }
      var body = {};
      if (editing.id) { body.id = editing.id; }
      kind.fields.forEach(function (f) { body[f.key] = draft[f.key] === undefined ? null : draft[f.key]; });
      rest(ev.currentTarget, 'Saving…');
      send('PUT', '/api/routine/' + kind.id, body).then(function (answer) { if (answer) { saved(); } else { back(); } });
    }));
    actions.appendChild(button('btn', 'Cancel', null, stopEditing));
    // Taking one away asks once more: a second tap does it.
    if (editing.id && !kind.fixed) {
      var word = kind.versioned ? 'Stop it' : 'Remove';
      actions.appendChild(button('btn gone' + (editing.sure ? ' sure' : ''), editing.sure ? word + '? Tap again' : word, null, function (ev) {
        if (editing.busy) { return; }
        if (!editing.sure) { editing.sure = true; render(); return; }
        rest(ev.currentTarget, kind.versioned ? 'Stopping…' : 'Removing…');
        send('DELETE', '/api/routine/' + kind.id + '/' + encodeURIComponent(editing.id)).then(function (answer) {
          if (answer) { saved(); } else { mine.sure = false; back(); }
        });
      }));
    }
    form.appendChild(actions);
    page.appendChild(form);
    if (kind.versioned) { page.appendChild(el('p', 'empty', 'Changes count from today on.')); }
  }

  // Every item of a kind, each opening the editor, and a way to add one.
  function renderList(page) {
    var kind = kindOf(listing);
    var head = el('div', 'edithead');
    head.appendChild(button('nav', '‹', 'Back', function () { swap(-1, function () { listing = null; render(); }); }));
    head.appendChild(el('h2', null, kind.name));
    page.appendChild(head);
    var list = el('div', 'list rows');
    itemsOf(kind).forEach(function (x) {
      var cls = x.colour ? 'c-' + x.colour : x.area ? areaClass(x.area) : '';
      list.appendChild(openCard(cls, nameOf(kind, x), sublineOf(kind, x), function () { edit(kind.id, x); }));
    });
    page.appendChild(list);
    if (!kind.fixed) {
      page.appendChild(button('btn newbtn', 'New ' + kind.one, null, function () { edit(kind.id, null); }));
    }
  }

  // What tells two items apart in a list: when a step is, a phase's dates, a product's detail.
  function sublineOf(kind, x) {
    if (kind.id === 'steps') { var m = data.routine.moments.filter(function (y) { return y.id === x.moment; })[0]; return m ? m.name : null; }
    if (kind.id === 'phases') { return dayMonth(x.from) + (x.until ? ' to ' + dayMonth(x.until) : ' onward'); }
    if (kind.id === 'products') { return x.detail || x.use || null; }
    return null;
  }

  function openCard(cls, title, sub, onOpen) {
    var card = el('div', 'card ' + (cls ? 'spot ' + cls : ''));
    var grow = el('div', 'grow');
    grow.appendChild(el('div', 'title', title));
    if (sub) { var s = el('div', 'sub'); s.appendChild(el('span', 'area', sub)); grow.appendChild(s); }
    // The whole card opens it, not just the line of text, so a tap anywhere on it lands.
    card.classList.add('opens');
    card.setAttribute('role', 'button');
    card.tabIndex = 0;
    card.addEventListener('click', onOpen);
    card.appendChild(grow);
    return card;
  }

  // The bottom of the Plan: every part of the routine, each with how many it has.
  function setup(page) {
    page.appendChild(el('h2', null, 'Routine setup'));
    var list = el('div', 'list rows setup');
    data.kinds.forEach(function (k) {
      var count = k.single ? null : itemsOf(k).length;
      var card = openCard('', k.name, null, function () { showList(k.id); });
      if (count !== null) { card.appendChild(el('span', 'countchip', String(count))); }
      list.appendChild(card);
    });
    page.appendChild(list);
  }

  // ── Products ──

  // What to buy first, then what is at home for the routine as it stands, then what no current step uses.
  function renderProducts(page) {
    var used = {};
    data.routine.steps.forEach(function (s) { if (s.product && !ended(s, data.today)) { used[s.product] = true; } });
    var mine = data.routine.products.filter(have);
    var toGet = data.routine.products.filter(function (p) { return !have(p); });
    [['To buy', toGet], ['Have', mine.filter(function (p) { return used[p.id]; })],
      ['Not in routine', mine.filter(function (p) { return !used[p.id]; })]].forEach(function (group) {
      if (!group[1].length) { return; }
      page.appendChild(el('h2', null, group[0]));
      var list = el('div', 'list rows');
      group[1].forEach(function (p) {
        var card = el('div', 'card pcard spot ' + areaClass(p.area));
        var what = el('div', 'pwhat');
        what.appendChild(el('div', 'pname', p.name));
        what.appendChild(facts('pmeta', [p.use, p.detail, p.shop]));
        what.setAttribute('role', 'button');
        what.tabIndex = 0;
        what.title = 'Change ' + p.name;
        what.addEventListener('click', function () { edit('products', p); });
        card.appendChild(what);
        card.appendChild(cartButton(p, true));
        list.appendChild(card);
      });
      page.appendChild(list);
    });
    page.appendChild(button('btn newbtn', 'New product', null, function () { edit('products', null); }));
  }

  // ── Check-in: once a week, how bad each problem was ──

  // From Saturday, until every question of this week has an answer (one answer alone does not finish the week).
  function needsCheckin() {
    return weekday(data.today) >= 5 && unanswered().length > 0;
  }

  function unanswered() {
    var mon = monday(data.today);
    return data.routine.questions.filter(function (q) { return score(mon, q.id) === null; });
  }

  function score(week, q) {
    for (var i = 0; i < data.ratings.length; i++) {
      if (data.ratings[i].week === week && data.ratings[i].question === q) { return data.ratings[i].score; }
    }
    return null;
  }

  // One problem with its four answers; a tap lights at once, from what is shown (a second tap before the answer
  // counts too), and a failed save puts it back. onAnswer runs on each tap (Today holds its cards in place).
  function questionCard(q, week, onAnswer) {
    var card = el('div', 'card spot ' + areaClass(q.area));
    card.dataset.question = q.id;
    card.appendChild(el('div', 'title', q.name));
    var seg = el('div', 'seg');
    var now = score(week, q.id);
    data.routine.answers.forEach(function (a, n) {
      seg.appendChild(button('segbtn' + (now === n ? ' on' : ''), a.name, null, function (ev) {
        var b = ev.currentTarget, off = b.classList.contains('on');
        seg.querySelectorAll('.segbtn').forEach(function (x) { x.classList.toggle('on', x === b && !off); });
        if (onAnswer) { onAnswer(); }
        send('PUT', '/api/ratings', { week: week, question: q.id, score: off ? null : n });
      }));
    });
    card.appendChild(seg);
    return card;
  }

  function renderCheckin(page) {
    var week = monday(data.today);
    page.appendChild(el('h2', null, 'Week of ' + dayMonth(week)));
    var list = el('div', 'list');
    data.routine.questions.forEach(function (q) { list.appendChild(questionCard(q, week)); });
    page.appendChild(list);
    page.appendChild(el('h2', null, 'Over the weeks'));
    // Each on a card of its own, as everything else (the opened step shows the same bars inside its card).
    var trend = progress();
    trend.classList.add('card');
    page.appendChild(trend);
    var done = kept();
    if (done) {
      page.appendChild(el('h2', null, 'Done in 4 weeks'));
      done.classList.add('card');
      page.appendChild(done);
    }

    // The Sunday reminder to do this, and when it comes.
    var foot = el('div', 'card reminders');
    var said = el('span', null, data.checkinReminder ? 'Reminder: Sundays at ' : 'Reminder: off');
    if (data.checkinReminder) {
      var at = document.createElement('input');
      at.type = 'time';
      at.className = 'timein';
      at.value = data.checkinTime;
      at.setAttribute('aria-label', 'Reminder time');
      at.addEventListener('change', function () {
        if (at.value && at.value !== data.checkinTime) { send('PUT', '/api/settings', { checkinTime: at.value }); }
      });
      said.appendChild(at);
    }
    foot.appendChild(said);
    foot.appendChild(button('btn small', data.checkinReminder ? 'Turn off' : 'Turn on', null, function () {
      send('PUT', '/api/settings', { checkinReminder: !data.checkinReminder });
    }));
    page.appendChild(foot);
  }

  // How often each step was done over the last four weeks up to yesterday (today is still open), counted as the
  // rings count: a skipped or forgotten step is a miss, optional steps are left out. Steps sharing a name (the same
  // product at another time) make one row. Least done first, so what slips is on top; each row a bar and its count.
  function kept() {
    var first = null;
    data.ticks.forEach(function (t) { if (first === null || t.date < first) { first = t.date; } });
    if (first === null) { return null; }
    var from = addDays(data.today, -28);
    if (from < first) { from = first; }
    var rows = {}, order = [];
    for (var d = from; d < data.today; d = addDays(d, 1)) {
      required(data.dayMap[d]).forEach(function (id) {
        var s = data.steps[id];
        if (!s) { return; }
        var key = s.title;
        if (!rows[key]) { rows[key] = { title: s.title, area: s.area, due: 0, done: 0 }; order.push(key); }
        rows[key].due++;
        if (data.done[d + '|' + id]) { rows[key].done++; }
      });
    }
    if (!order.length) { return null; }
    var list = order.map(function (k) { return rows[k]; });
    list.sort(function (a, b) { return a.done / a.due - b.done / b.due || b.due - a.due; });
    var box = el('div', 'trend');
    list.forEach(function (r) {
      var row = el('div', 'trow ' + areaClass(r.area));
      row.appendChild(el('span', 'tname', r.title));
      var bar = el('span', 'kbar');
      bar.style.setProperty('--k', r.done / r.due);
      bar.setAttribute('role', 'img');
      bar.setAttribute('aria-label', r.title + ': done ' + r.done + ' of ' + r.due + ' times');
      row.appendChild(bar);
      var n = el('span', 'kn');
      n.appendChild(el('b', null, String(r.done)));
      n.appendChild(document.createTextNode('/' + r.due));
      n.setAttribute('aria-hidden', 'true');
      row.appendChild(n);
      box.appendChild(row);
    });
    return box;
  }

  // Each problem as a row of small bars, one per week, taller for a worse week; the latest week fully lit. A chip
  // says Better or Worse when the latest answer differs from the first; nothing when it is the same.
  function progress() {
    var weeks = [];
    data.ratings.forEach(function (r) { if (weeks.indexOf(r.week) < 0) { weeks.push(r.week); } });
    weeks.sort();
    var box = el('div', 'trend');
    if (!weeks.length) { box.appendChild(el('p', 'empty', 'No check-ins yet.')); return box; }
    var answers = data.routine.answers;
    var top = answers.length - 1;
    var shown = weeks.slice(-12);
    data.routine.questions.forEach(function (q) {
      var row = el('div', 'trow ' + areaClass(q.area));
      row.appendChild(el('span', 'tname', q.name));
      var bars = el('span', 'bars');
      bars.setAttribute('role', 'img');
      var said = [];
      shown.forEach(function (w, i) {
        var s = score(w, q.id);
        var b = el('span', 'wk' + (i === shown.length - 1 ? ' last' : ''));
        var word = s === null ? 'no answer' : (answers[s] || {}).name;
        b.title = 'Week of ' + dayMonth(w) + ': ' + word;
        said.push(dayMonth(w) + ' ' + word);
        if (s === null) { b.classList.add('none'); } else { b.style.setProperty('--s', top ? s / top : 0); }
        bars.appendChild(b);
      });
      bars.setAttribute('aria-label', q.name + ': ' + said.join(', '));
      row.appendChild(bars);
      var answered = weeks.filter(function (w) { return score(w, q.id) !== null; });
      var change = el('span', 'tsay');
      if (answered.length >= 2) {
        var a = score(answered[0], q.id);
        var b2 = score(answered[answered.length - 1], q.id);
        if (b2 !== a) {
          change.className = 'tsay ' + (b2 < a ? 'up' : 'down');
          change.innerHTML = b2 < a ? ARROW_DOWN : ARROW_UP;
          change.appendChild(document.createTextNode(b2 < a ? 'Better' : 'Worse'));
        }
      }
      row.appendChild(change);
      box.appendChild(row);
    });
    return box;
  }
  // Less of a problem is better, so better points down.
  var ARROW_DOWN = '<svg viewBox="0 0 12 12" aria-hidden="true"><path d="M6 2v8M2.5 6.5 6 10l3.5-3.5"/></svg>';
  var ARROW_UP = '<svg viewBox="0 0 12 12" aria-hidden="true"><path d="M6 10V2M2.5 5.5 6 2l3.5 3.5"/></svg>';

  // ── notifications, straight to the home-screen app ──
  // On every open: if they are on, make sure this phone is still signed up (iOS sometimes drops it quietly)
  // and tell the server; if not, ask. iOS only shows its permission prompt after a tap, so the asking is a
  // button. A browser tab never asks: on iOS only the home-screen app can get notifications. Nor does the app
  // opened inside the launcher (framed, below).

  function standalone() {
    return window.navigator.standalone === true || window.matchMedia('(display-mode: standalone)').matches;
  }

  var pushReg = null;
  var inPanel = {};   // tag -> true for the notifications in the panel just now
  var panelKnown = false;   // no bells until the panel has been looked at, so none flashes on opening

  var BELL_ICON = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15z"/><path d="M10 20.5a2.2 2.2 0 0 0 4 0"/></svg>';

  // A step with a reminder time gets a
  // small bell while it is still to do and has no notification in the panel: one tap puts its reminder back there, so
  // it waits until the step is done. No bell before that time: its reminder comes by itself then.
  function bellButton(s, finished) {
    var text = data.daily && data.daily[s.id];
    if (!text || finished || notYet(s.id) || chosen !== data.today || !pushReg || !panelKnown || inPanel[s.id] || Notification.permission !== 'granted') { return null; }
    var b = button('bellbtn', null, 'Remind me again', function () {
      inPanel[s.id] = true;
      remindAgain(s.id, text);
      render();
    });
    b.innerHTML = BELL_ICON;
    return b;
  }

  // Whether a step's daily reminder is still to come today (its time, as hh:mm on this phone, is later than now).
  // The day runs from six to six, so at one at night a 23:00 reminder has already been.
  function notYet(tag) {
    var at = data.daily && data.daily[tag] && data.daily[tag].at;
    if (!at) { return false; }
    var d = new Date();
    return intoDay(d.getHours() * 60 + d.getMinutes()) < intoDay(+at.slice(0, 2) * 60 + +at.slice(3, 5));
  }

  // Minutes since the day began at six in the morning.
  function intoDay(minutes) { return (minutes - DAY_STARTS * 60 + 1440) % 1440; }

  function showReminder(tag, text) {
    return pushReg.showNotification(text.title, { body: text.body, tag: tag, icon: '/icon-192.png', silent: true, data: { url: '/#do=' + encodeURIComponent(tag), tag: tag, day: data.today } });
  }

  // Which step a notification in the panel is for. iOS drops the tag, so the step's id also rides in the
  // notification's data, and older ones without it are known by their words.
  function tagOf(n) {
    if (n.tag) { return n.tag; }
    if (n.data && n.data.tag) { return n.data.tag; }
    var texts = data.daily || {};
    var found = Object.keys(texts).filter(function (id) { return texts[id].title === n.title && texts[id].body === n.body; })[0];
    if (found) { return found; }
    return Object.keys(data.steps).filter(function (id) { return data.steps[id].title === n.title; })[0] || null;
  }

  // A step's notification nobody wants: the step has no reminder time (only those remind), however
  // it got there (a bell tapped before, an older version of the app).
  function unwanted(tag) {
    return !!data.steps[tag] && !(data.daily && data.daily[tag]);
  }

  function remindAgain(tag, text) {
    showReminder(tag, text).catch(function () {});
  }

  // Which notifications are in the panel; draws again only when that changed, so the bells match. Runs after every
  // load too: the first look can come before the routine is there, and is then skipped. A reminder from a day
  // that is over goes, and so does one whose step is ticked or skipped today, however it came back, or whose reminder
  // time hasn't come yet.
  function refreshPanel() {
    if (!pushReg || !pushReg.getNotifications || !data) { return; }
    tellWorker();
    pushReg.getNotifications().then(function (shown) {
      var now = {};
      shown.forEach(function (n) {
        if (n.data && n.data.day && n.data.day < data.today) { n.close(); return; }
        var tag = tagOf(n);
        if (tag && (data.done[data.today + '|' + tag] || data.skipped[data.today + '|' + tag] || notYet(tag) || unwanted(tag))) { n.close(); return; }
        if (tag) { now[tag] = true; }
      });
      // Redrawn only when bells can show (notifications allowed), and never while the opening's parts spring in:
      // a redraw then swapped the moving parts for still ones. Before the opening starts it draws at once, so the
      // bells are there from the first frame instead of popping in after it.
      if (!panelKnown || Object.keys(now).sort().join() !== Object.keys(inPanel).sort().join()) {
        panelKnown = true; inPanel = now;
        if (Notification.permission === 'granted') { if (beforeOpening()) { render(); } else { afterOpening(render); } }
      }
      panelLooked();
    }).catch(panelLooked);
  }
  // The opening waits (at most 300 ms) for the first look at the panel, so the bells are drawn before the parts move.
  var openingOver = false, panelLooked = function () {};
  afterOpening(function () { openingOver = true; });
  function beforeOpening() { return !openingOver && !(window.osmosisStart && window.osmosisStart.parts !== undefined); }
  function holdForPanel() {
    if (!window.osmosisStartDone || !beforeOpening()) { return; }
    window.osmosisStartHold = new Promise(function (go) {
      panelLooked = function () { panelLooked = function () {}; go(); };
      setTimeout(function () { panelLooked(); }, 300);
    });
  }

  // Ticking or skipping today's step takes its reminder out of the panel at once (each daily reminder is tagged
  // with its step's id).
  // And again a few seconds later: until the phone takes up the new worker, the older one can put a tapped reminder
  // back a moment after the tap.
  function clearReminder(id) {
    if (chosen !== data.today || !pushReg || !pushReg.getNotifications) { return; }
    tellWorker();
    delete inPanel[id];
    var day = data.today;
    var close = function () {
      var key = day + '|' + id;
      if (!data || data.today !== day || !(data.done[key] || data.skipped[key])) { return; }
      pushReg.getNotifications().then(function (shown) {
        shown.forEach(function (n) { if (tagOf(n) === id) { n.close(); } });
      }).catch(function () {});
    };
    close();
    setTimeout(close, 3000);
  }

  // Tells the service worker which of today's steps are ticked or skipped. It closes their reminders itself (on
  // iOS the page's own close() can miss one the worker drew) and never puts one back after a tap.
  function tellWorker() {
    var to = pushReg && pushReg.active;
    if (!to || !data || !data.today) { return; }
    var start = data.today + '|';
    var tags = Object.keys(data.done).concat(Object.keys(data.skipped))
      .filter(function (k) { return k.indexOf(start) === 0; })
      .map(function (k) { return k.slice(start.length); });
    try { to.postMessage({ type: 'dealt', day: data.today, tags: tags }); } catch (e) {}
  }

  // Inside the launcher (the site shows each app full screen in a frame named "osmosis-app:<n>") the app never
  // asks: the launcher makes the page look like the home-screen app, yet a framed page can't get notifications, so
  // the banner showed and could never work. Something unreadable about the frame counts as framed.
  function framed() {
    if (document.documentElement.classList.contains('osmosis-framed')) { return true; }
    try { return /^osmosis-app:/.test(window.name) && window.top !== window.self; } catch (e) { return true; }
  }

  function setUpPush() {
    if (!standalone() || !('serviceWorker' in navigator) || !('PushManager' in window) || !('Notification' in window)) { return; }
    var granted = Notification.permission === 'granted';
    if (granted) { holdForPanel(); }
    var ready = navigator.serviceWorker.register('/sw.js');
    ready.then(function (reg) {
      pushReg = reg;
      // Already allowed: the sign-up check waits for the opening, so it never holds up the routine.
      if (Notification.permission === 'granted') { afterOpening(function () { subscribe(reg); }); refreshPanel(); }
    }).catch(function () {});
    // The ask shows at once, from the permission the page already knows, so it never pushes the page down late.
    if (!granted && !framed()) { askForPush(ready, Notification.permission === 'denied'); }
  }

  // "Not now" holds for a week (this phone only): the banner came back on every open, the "off in Settings" note too.
  var LATER = 7 * 24 * 3600 * 1000;
  function askedLately() {
    try { return Date.now() - Number(localStorage.getItem('care-push-later') || 0) < LATER; } catch (e) { return false; }
  }

  // "Turn on" says "Turning on…" while iOS asks; a sign-up that fails turns the line red with "Try again".
  function askForPush(ready, denied, failed) {
    var box = $('pushask'), on = $('pushon');
    if (askedLately()) { box.hidden = true; return; }
    $('pushsay').textContent = failed ? 'Notifications did not turn on'
      : denied ? 'Notifications are off for Care. Turn them on in Settings › Notifications › Care.'
      : "Get Care's reminders as quiet notifications.";
    box.classList.toggle('bad', !!failed);
    on.hidden = denied && !failed;
    on.disabled = false;
    on.textContent = failed ? 'Try again' : 'Turn on';
    box.hidden = false;
    $('pushlater').onclick = function () {
      box.hidden = true;
      try { localStorage.setItem('care-push-later', String(Date.now())); } catch (e) {}
    };
    on.onclick = function () {
      if (on.disabled) { return; }
      on.disabled = true; on.textContent = 'Turning on…';
      // Straight from the tap, or iOS refuses to ask.
      Notification.requestPermission().then(function (p) {
        if (p !== 'granted') { return askForPush(ready, p === 'denied'); }
        return ready.then(function (reg) { return subscribe(reg, true); })
          .then(function () { box.hidden = true; refreshPanel(); }, function () { askForPush(ready, false, true); });
      });
    };
  }

  // Signing this phone up for reminders. Quiet: it is not a change (counting it as one threw away the routine's
  // answer when the sign-up went first), and a failure says nothing, as the phone tries again next time; only the
  // sign-up the owner asked for with "Turn on" (loud) passes a failure on, so the ask can say so.
  // Once a sign-up is told to the server, the next six hours of opens skip it: the server's key and the
  // phone's sign-up are remembered, so an open asks the server nothing about notifications.
  var SIGNED_UP = 'care-push-sent', TELL_EVERY = 6 * 3600 * 1000;
  function remembered() {
    try { return JSON.parse(localStorage.getItem(SIGNED_UP) || 'null'); } catch (e) { return null; }
  }
  function subscribe(reg, loud) {
    var told = remembered();
    return reg.pushManager.getSubscription().then(function (sub) {
      var key = sub && sub.options.applicationServerKey && told && told.key;
      if (key && told.endpoint === sub.endpoint && Date.now() - told.at < TELL_EVERY
        && same(new Uint8Array(sub.options.applicationServerKey), bytes(told.key))) { return null; }
      return fetch('/api/push/key', { credentials: 'same-origin', cache: 'no-store' })
        .then(function (r) { return r.ok ? r.json() : Promise.reject(new Error('no key')); })
        .then(function (answer) {
          var wanted = bytes(answer.key);
          // Signed up with another key (the server's was replaced): sign up again, or nothing arrives.
          var again = sub && sub.options.applicationServerKey && !same(new Uint8Array(sub.options.applicationServerKey), wanted)
            ? sub.unsubscribe().then(function () { return null; }) : Promise.resolve(sub);
          return again.then(function (had) {
            return had || reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: wanted });
          }).then(function (now) { return tellServer(now, answer.key); });
        });
    }).catch(function (e) { if (loud) { throw e; } });
  }
  function tellServer(sub, key, retry) {
    return csrfToken(retry).then(function (token) {
      var headers = { 'Content-Type': 'application/json' };
      headers[token.headerName] = token.token;
      return fetch('/api/push/subscription', { method: 'PUT', credentials: 'same-origin', redirect: 'manual', headers: headers,
        body: JSON.stringify(sub.toJSON()) });
    }).then(function (r) {
      // A token from before a deploy: once more with a fresh one.
      if (r.status === 403 && !retry) { return tellServer(sub, key, true); }
      if (!r.ok) { throw new Error('not saved ' + r.status); }
      try { localStorage.setItem(SIGNED_UP, JSON.stringify({ endpoint: sub.endpoint, key: key, at: Date.now() })); } catch (e) {}
    });
  }

  function bytes(b64url) {
    var s = atob(b64url.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((b64url.length + 3) % 4));
    var out = new Uint8Array(s.length);
    for (var i = 0; i < s.length; i++) { out[i] = s.charCodeAt(i); }
    return out;
  }

  function same(a, b) {
    if (a.length !== b.length) { return false; }
    for (var i = 0; i < a.length; i++) { if (a[i] !== b[i]) { return false; } }
    return true;
  }

  // A reminder tapped while the app is open changes the address to its step.
  window.addEventListener('hashchange', function () { readHash(); render(); });
  // Back on the page after a while (the phone's app switcher): fetch again, the day may have moved on. A reminder's
  // step only leads while the app is open from it.
  // Back after the day moved on, the page moves on to the new day before the answer comes.
  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { focus = null; return; }
    if (rollDay()) { render(); }
    load();
  });
  // Where the page was scrolled to, kept for this visit (as Home Control does): when iOS drops the app in the
  // background and loads it again, it opens where it was instead of back at the top. Only for the same tab and day, not
  // when a reminder opened it (that leads to its step); held while the page fills in, until the first touch or 5 s.
  var SCROLL_KEY = 'care-scroll', keptPlace = null, scrollSave = 0;
  try { keptPlace = JSON.parse(sessionStorage.getItem(SCROLL_KEY) || 'null'); } catch (e) {}
  if (keptPlace && (keptPlace.tab !== tab || !(keptPlace.top > 0) || /^#do=/.test(location.hash))) { keptPlace = null; }
  if (keptPlace && window.ResizeObserver) {
    var holdPlace = new ResizeObserver(function () {
      if (keptPlace && tab === keptPlace.tab && chosen === keptPlace.day) { $('page').scrollTop = keptPlace.top; }
    });
    Array.prototype.forEach.call($('screen').children, function (c) { holdPlace.observe(c); });
    var letGo = function () { keptPlace = null; holdPlace.disconnect(); };
    $('page').addEventListener('touchstart', letGo, { passive: true, once: true });
    $('page').addEventListener('wheel', letGo, { passive: true, once: true });
    setTimeout(letGo, 5000);
  }
  $('page').addEventListener('scroll', function () {
    if (scrollSave) { return; }
    scrollSave = requestAnimationFrame(function () {
      scrollSave = 0;
      try { sessionStorage.setItem(SCROLL_KEY, JSON.stringify({ tab: tab, day: chosen, top: Math.round($('page').scrollTop) })); } catch (e) {}
    });
  }, { passive: true });
  readHash();
  drawKept();
  // A reminder can arrive, or be swiped away, while the app is open: look at the panel again now and then. The page
  // left on screen across six in the morning moves on to the new day too.
  setInterval(function () {
    if (document.hidden) { return; }
    if (rollDay()) { render(); load(); }
    refreshPanel();
  }, 20000);
  load();
  setUpPush();
})();
