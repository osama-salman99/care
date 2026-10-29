// Care's notifications. The server encrypts each one for this phone; the phone's push service wakes this
// worker, which draws it. iOS cancels the subscription of an app that receives a push without showing one,
// so every push shows a notification. Silent: no sound or vibration, only the notification.
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (event) { event.waitUntil(self.clients.claim()); });

// Today in Amsterdam, as the server writes it (2026-10-29).
function today() { return new Date().toLocaleDateString('en-CA', { timeZone: 'Europe/Amsterdam' }); }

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
  }));
});

// A tap opens the app on the page the notification is about, and leaves the reminder in the panel: only ticking
// or skipping its item, or its day ending, takes it away. iOS removes a tapped notification itself, so one of
// today's that is gone a moment later is shown again (quietly, with the same words).
function keep(n) {
  var d = n.data || {};
  if (d.tag === 'welcome' || (d.day && d.day < today())) { return Promise.resolve(); }
  return new Promise(function (done) { setTimeout(done, 1000); }).then(function () {
    return self.registration.getNotifications();
  }).then(function (shown) {
    var still = shown.some(function (o) { return o.title === n.title && o.body === n.body; });
    if (!still) {
      return self.registration.showNotification(n.title, { body: n.body, tag: n.tag || undefined, icon: '/icon-192.png', silent: true, data: d });
    }
  }).catch(function () {});
}

self.addEventListener('notificationclick', function (event) {
  var url = new URL((event.notification.data && event.notification.data.url) || '/', self.location.origin).href;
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
