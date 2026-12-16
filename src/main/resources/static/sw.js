// Care's notifications. The server encrypts each one for this phone; the phone's push service wakes this
// worker, which draws it. iOS cancels the subscription of an app that receives a push without showing one,
// so every push shows a notification. Silent: no sound or vibration, only the notification.
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (event) { event.waitUntil(self.clients.claim()); });

// Today by the phone's clock, as the server counts it. A day runs from six in the morning to six the next
// morning, so before six it is still the day before.
var DAY_STARTS = 6;
function today() {
  var now = new Date();
  var early = intoDay(nowTime()) >= (24 - DAY_STARTS) * 60;
  return new Date(now.getTime() - (early ? 12 * 3600 * 1000 : 0)).toLocaleDateString('en-CA');
}

// Now by the phone's clock as hh:mm.
function nowTime() { return new Date().toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit', hour12: false }); }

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

// The open app says which of today's steps are ticked or skipped, {day, tags}, on every tick or skip and every look
// at the panel; their reminders close, where the phone allows it.
self.addEventListener('message', function (event) {
  var m = event.data || {};
  if (m.type !== 'dealt' || !m.day) { return; }
  var tags = {};
  (m.tags || []).forEach(function (t) { tags[t] = true; });
  event.waitUntil(self.registration.getNotifications().then(function (shown) {
    shown.forEach(function (n) { var d = n.data || {}; if (d.tag && d.day === m.day && tags[d.tag]) { n.close(); } });
  }).catch(function () {}));
});

// A tap opens the app on its step. The notification is gone then (iOS removes a tapped one) and is never drawn again
// by the app itself: on the iPhone a web app can neither list nor close its notifications, so one put back stayed on
// the lock screen after its step was ticked. Only the server's push draws a reminder, and only while it is still to do.
// A step's reminder opens Today on that step (#do=<step>); older ones carry only the plain address, so their tag says which.
self.addEventListener('notificationclick', function (event) {
  var d = event.notification.data || {};
  var to = d.url || '/';
  if (to.indexOf('#') < 0 && d.tag && d.tag !== 'welcome' && d.tag !== 'checkin') { to += '#do=' + encodeURIComponent(d.tag); }
  var url = new URL(to, self.location.origin).href;
  event.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(function (open) {
    for (var i = 0; i < open.length; i++) {
      if ('focus' in open[i]) {
        var c = open[i];
        return c.focus().then(function () { return c.navigate ? c.navigate(url) : null; }).catch(function () {});
      }
    }
    return self.clients.openWindow(url);
  }));
});
