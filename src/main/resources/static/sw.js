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
// ticked or skipped that day, or its reminder time hasn't come yet.
function keep(n) {
  var d = n.data || {};
  if (d.tag === 'welcome' || (d.day && d.day < today())) { return Promise.resolve(); }
  return new Promise(function (done) { setTimeout(done, 1000); }).then(function () {
    return self.registration.getNotifications();
  }).then(function (shown) {
    var still = shown.some(function (o) { return o.title === n.title && o.body === n.body; });
    if (still) { return; }
    return finished(d.tag, d.day || today()).then(function (over) {
      if (!over) {
        // Put back, then asked once more a few seconds on: a Skip made in the app just opened can land in between.
        return self.registration.showNotification(n.title, { body: n.body, tag: n.tag || undefined, icon: '/icon-192.png', silent: true, data: d })
          .then(function () { return new Promise(function (done) { setTimeout(done, 5000); }); })
          .then(function () { return finished(d.tag, d.day || today()); })
          .then(function (now) {
            if (!now) { return; }
            return self.registration.getNotifications().then(function (shown) {
              shown.forEach(function (o) { if (o.title === n.title && o.body === n.body) { o.close(); } });
            });
          });
      }
    });
  }).catch(function () {});
}

// Now in Amsterdam as hh:mm, to compare with a reminder's time.
function nowTime() { return new Date().toLocaleTimeString('en-GB', { timeZone: 'Europe/Amsterdam', hour: '2-digit', minute: '2-digit', hour12: false }); }

// Whether a step is done with for now on a day, asked of the server: ticked or skipped, or its reminder time not come
// yet today. When the server can't be asked, it isn't.
function finished(step, day) {
  if (!step) { return Promise.resolve(false); }
  return fetch('/api/care', { credentials: 'same-origin' }).then(function (r) { return r.ok ? r.json() : {}; }).then(function (c) {
    var same = function (x) { return x.date === day && x.step === step; };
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
