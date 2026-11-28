// Care's notifications. The server encrypts each one for this phone; the phone's push service wakes this
// worker, which draws it. iOS cancels the subscription of an app that receives a push without showing one,
// so every push shows a notification. Silent: no sound or vibration, only the notification.
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (event) { event.waitUntil(self.clients.claim()); });

// Today in Amsterdam, as the server writes it (2026-10-29). A day runs from six in the morning to six the next
// morning, so before six it is still the day before.
var DAY_STARTS = 6;
function today() {
  var now = new Date();
  var early = intoDay(nowTime()) >= (24 - DAY_STARTS) * 60;
  return new Date(now.getTime() - (early ? 12 * 3600 * 1000 : 0)).toLocaleDateString('en-CA', { timeZone: 'Europe/Amsterdam' });
}

// Minutes since six in the morning for an hh:mm time, so 01:00 comes after 23:00 within a day.
function intoDay(hhmm) { return (+hhmm.slice(0, 2) * 60 + +hhmm.slice(3, 5) - DAY_STARTS * 60 + 1440) % 1440; }

// Each push first clears the reminders of days that are over, so yesterday's never pile up under today's.
self.addEventListener('push', function (event) {
  var m = {};
  try { m = event.data ? event.data.json() : {}; } catch (e) { m = { body: event.data ? event.data.text() : '' }; }
  var day = m.day || today();
  event.waitUntil(self.registration.getNotifications().then(function (shown) {
    shown.forEach(function (n) { var d = n.data && n.data.day; if (!d || d < day) { n.close(); } });
  }).catch(function () {}).then(function () {
    return self.registration.showNotification(m.title || 'Care', {
      body: m.body || '',
      tag: m.tag || undefined,
      icon: '/icon-192.png',
      silent: true,
      data: { url: m.url || '/', tag: m.tag || null, day: day }
    });
  }).then(badge));
});

// No number on the home-screen icon: each reminder clears one an older version left.
function badge() {
  if (!('clearAppBadge' in self.navigator)) { return Promise.resolve(); }
  return self.navigator.clearAppBadge().catch(function () {});
}

// A tap opens the app on the page the notification is about, and leaves the reminder in the panel: only ticking
// or skipping its item, or its day ending, takes it away. iOS removes a tapped notification itself, so one of
// today's that is gone a moment later is shown again (quietly, with the same words), unless its step is already
// ticked or skipped that day, or its reminder time hasn't come yet. It is put back only once the app is off the
// screen: while it is open the user is dealing with that step there. Put back too early, a Skip made a few seconds
// later could leave it in the panel for good (2026-11-24).
function keep(n) {
  var d = n.data || {};
  var day = d.day || today();
  if (d.tag === 'welcome' || day < today()) { return Promise.resolve(); }
  return new Promise(function (done) { setTimeout(done, 1000); }).then(function () {
    return self.registration.getNotifications();
  }).then(function (shown) {
    var still = shown.some(function (o) { return o.title === n.title && o.body === n.body; });
    if (still) { return; }
    return offScreen().then(function () {
      if (dealtWith(d.tag, day)) { return; }
      return finished(d.tag, day, d.asked).then(function (over) {
        if (over || dealtWith(d.tag, day)) { return; }
        // Put back, then asked once more a few seconds on: a Skip made in the app just opened can land in between.
        return self.registration.showNotification(n.title, { body: n.body, tag: n.tag || undefined, icon: '/icon-192.png', silent: true, data: d })
          .then(function () { return new Promise(function (done) { setTimeout(done, 5000); }); })
          .then(function () { return dealtWith(d.tag, day) || finished(d.tag, day, d.asked); })
          .then(function (now) {
            if (!now) { return; }
            return self.registration.getNotifications().then(function (shown) {
              shown.forEach(function (o) { if (o.title === n.title && o.body === n.body) { o.close(); } });
            });
          });
      });
    });
  }).catch(function () {});
}

// Resolves once no window of the app is on the screen, looking every second for at most 30 seconds.
function offScreen() {
  var until = Date.now() + 30000;
  var look = function () {
    return self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(function (open) {
      var seen = open.some(function (c) { return c.visibilityState === 'visible'; });
      if (!seen || Date.now() > until) { return; }
      return new Promise(function (done) { setTimeout(done, 1000); }).then(look);
    });
  };
  return look().catch(function () {});
}

// Today's steps the open app says are ticked or skipped, {day, tags}. The app tells the worker on every tick or
// skip, on every look at the panel and on the way out, and the worker closes their reminders itself: a reminder it
// drew may be one the page can't close on iOS, and a put-back after a tap must not need the server to know.
var dealt = { day: null, tags: {} };
self.addEventListener('message', function (event) {
  var m = event.data || {};
  if (m.type !== 'dealt' || !m.day) { return; }
  dealt = { day: m.day, tags: {} };
  (m.tags || []).forEach(function (t) { dealt.tags[t] = true; });
  event.waitUntil(self.registration.getNotifications().then(function (shown) {
    shown.forEach(function (n) { var d = n.data || {}; if (d.tag && d.day === m.day && dealt.tags[d.tag]) { n.close(); } });
  }).catch(function () {}));
});
function dealtWith(tag, day) { return !!tag && dealt.day === day && !!dealt.tags[tag]; }

// Now in Amsterdam as hh:mm, to compare with a reminder's time.
function nowTime() { return new Date().toLocaleTimeString('en-GB', { timeZone: 'Europe/Amsterdam', hour: '2-digit', minute: '2-digit', hour12: false }); }

// Whether a step is done with for now on a day, asked of the server: ticked or skipped, its reminder time not come
// yet today, or its reminder taken away (a step without one kept
// coming back after its reminder was gone). One the user asked for with the bell stays. When the server can't be
// asked, it isn't.
function finished(step, day, asked) {
  if (!step) { return Promise.resolve(false); }
  return fetch('/api/care', { credentials: 'same-origin' }).then(function (r) { return r.ok ? r.json() : {}; }).then(function (c) {
    var same = function (x) { return x.date === day && x.step === step; };
    if (c.today && step !== 'checkin' && !asked && !(c.daily && c.daily[step])) { return true; }
    var at = c.daily && c.daily[step] && c.daily[step].at;
    if (at && day === today() && intoDay(nowTime()) < intoDay(at)) { return true; }
    return (c.ticks || []).some(same) || (c.skips || []).some(same);
  }).catch(function () { return false; });
}

// A step's reminder opens Today on that step (#do=<step>); older ones carry only the plain address, so their tag says which.
self.addEventListener('notificationclick', function (event) {
  var d = event.notification.data || {};
  var to = d.url || '/';
  if (to.indexOf('#') < 0 && d.tag && d.tag !== 'welcome' && d.tag !== 'checkin') { to += '#do=' + encodeURIComponent(d.tag); }
  var url = new URL(to, self.location.origin).href;
  event.waitUntil(Promise.all([keep(event.notification), self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(function (open) {
    for (var i = 0; i < open.length; i++) {
      if ('focus' in open[i]) {
        var c = open[i];
        return c.focus().then(function () { return c.navigate ? c.navigate(url) : null; }).catch(function () {});
      }
    }
    return self.clients.openWindow(url);
  })]));
});
