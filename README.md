# care

Taking care of yourself, day by day: medicine and vitamins, teeth, scalp, hair and skin. What to do, when, with what, and whether it is working.

It runs at `care.<your domain>`, behind the sign-in of [auth-core](https://github.com/<owner>/auth-core).

Who may do what: the owner everything; anyone else only what the sign-in service gives them. Any `care:`
privilege opens the page; `care:view` reads the routine, what Cart holds of it and the notification key,
`care:edit` makes every change: ticks, skips, the routine setup, check-in answers, settings, a phone's
notification sign-up, and "Add to Cart" (only the routine's own products, onto Cart's "Care" list).
Someone holding no `care:` privilege sees a "no access" page. The service worker, manifest and icons stay public.

## What it does

- **The whole routine lives in the database** and is changed on the page, never by a deploy. Under the Plan,
  "Routine setup" lists every part of it: steps, products, phases, times of day, body parts, check-in questions,
  check-in answers and the weather tip. Each opens the same editor, built from one description of the fields
  (`Kinds.java`); the server checks every change against the same description. Items are added, changed and
  removed there; an item still used by another (a product a step uses) can't be removed, a phase that has begun
  can't be removed or moved into the past, and check-in answers can be renamed but not added or removed, as stored
  answers count on their number. Tapping a step, a phase's text or a product opens its editor directly.
  `src/main/resources/routine.json` only fills an empty database, and adds a kind or a step it has never had.
- **The steps** are kept as versions (table `step_version`; everything else in `routine_part`). A change to a step
  counts from that day onward: it is saved as a new version from today, so earlier days keep the schedule they
  had, and a second change on the same day replaces the first. "Stop it" ends a step yesterday. A step has its
  time of day, days per phase (or only some dates), a last day, how long and how, whether it is optional, a
  reminder time with its own title and text, and whether it shows the four-week check-in trend.
- **Today** opens on today's steps, grouped by moment (in the morning, in the shower, after it, during the day, at bedtime); the moment
  to look at now is marked, and bedtime takes over from nine in the evening. A day runs from six in the morning, so
  until then Today still shows the evening before, and its bedtime steps can still be ticked. Tapping a step shows how to do it and its
  product. The week strip above picks another day; each day's ring fills as its steps are ticked. Steps
  that are optional (a water-only rinse) don't count towards the ring. Ticking works up to one day ahead.
  A step can also be skipped for the day (no product, or not today): it moves down with the done ones;
  "Undo skip" puts it back, and ticking it marks it done after all. Once a day is over, whatever was left
  unticked shows as skipped too. Skipped steps, either kind, count as missed in the day's ring.
  The "Add a step" card at the bottom puts a step from another weekday on that day too (the scalp scrub on a Tuesday,
  say), or one with no fixed days at all (shampoo, when needed): it joins its moment and the day's ring like the day's own steps, and "Remove" takes it off again.
- **Phone reminders**: each step with a reminder time gets a notification at that time (in the starter routine 07:00 for
  the morning supplements and lip balm, 23:00 for the evening lip balm), titled with the step and its time of day underneath, each only while
  its step is still neither ticked nor skipped; on Sunday at 19:00 (or the time set on Check-in) the
  week's check-in when it is still empty. Each is sent once a day, and not at all if the service was down for more
  than two hours past its time. Ticking or skipping an item takes its notification away where the phone allows it (an iPhone does not let a web app take one away), and so does its day ending (at the next reminder or when the app is next opened); tapping one opens the app on its step; every item still to do today has a small
  bell that puts a notification for it in the panel when there is none (only the items above are sent on their own); a step with a
  reminder time has no bell before that time, and nothing for it stays in the panel before then. The app never draws a
  reminder by itself: one drawn that way could not be taken away on an iPhone once its step was ticked. They have no off switch in the app; the Sunday check-in reminder has one, with its time, at the foot of Check-in.
- **Notifications** go straight to the home-screen app (standard Web Push, through Apple's push service, encrypted
  so only the phone can read them), with no sound or vibration. Each time the home-screen app opens it checks: if
  they are on, it makes sure the phone is still signed up; if not, it shows a "Turn on" banner (iOS only shows its
  permission prompt after a tap). A new sign-up gets a first notification at once. Until a phone has signed up,
  the reminder goes to an ntfy topic instead, if one is set. A browser tab never asks: on iOS only the home-screen app
  can get notifications. Whether the text shows on the lock screen is the phone's setting (Settings › Notifications
  › Care › Show Previews › When Unlocked).
- **Running low / Add to Cart** puts the product on a "Care" list in Cart (the shopping-list app), with the shop name as
  its note. Care passes your own login on to Cart, which checks it with the sign-in service as for any visit; the
  list is made if it isn't there.
- **Check-in**: once a week, each of the routine's problems (five in the starter routine) rated None / A little /
  Some / A lot. Below it, every week as a row of dots per problem, and whether the latest week is better or worse than
  the first; a step marked as a check shows the same.
- **Plan** shows a whole week of either phase; **Products** what to buy and what is at home; a product ticked off in Cart counts as at home.

## How it works

A Spring Boot service (Java 25) with a plain web page and a service worker, so it installs as a
home-screen app. The routine, ticks, check-ins and phone sign-ups are kept in PostgreSQL. It talks to
the sign-in service (osmosis-auth) to check every login, to Cart for "Add to Cart", to Apple's or
another browser's push service for notifications, and, if a place is set, to Open-Meteo (no key) for
the weather tip. The key that signs notifications is made on first start and kept in the database.

## Running

Java 25 and Spring Boot 4, with auth-core and version-core as submodules (`git clone --recurse-submodules`). Build
with `./gradlew clean build --parallel`; the tests use an in-memory database. To start it, give it a
PostgreSQL database and the settings below, then run `java -jar build/libs/care-1.0.0.jar`. Signing in
needs osmosis-auth running too; its README shows how to run the sign-in and the apps on one machine. A new Care starts with a made-up
routine (`src/main/resources/routine.json`): change it on the page.

Settings, as environment variables:

| Setting | What it is |
|---|---|
| `BASE_DOMAIN` | Your domain; the page is `care.<domain>`, the sign-in `auth.<domain>` |
| `CARE_DB_URL` | PostgreSQL address (default `jdbc:postgresql://localhost:5432/care`) |
| `CARE_DB_USER`, `CARE_DB_PASSWORD` | Its login (user default `care`) |
| `CARE_ZONE` | The time zone of the routine's times, as `Europe/Amsterdam` (default: the server's) |
| `CARE_WEATHER_LATITUDE`, `CARE_WEATHER_LONGITUDE` | Optional: where you live, for the cold-and-wind tip |
| `CARE_REMINDERS_NTFY_URL` | Optional: an ntfy topic for reminders while no phone has signed up for notifications |
| `CARE_CART_URL` | Cart's address (default `http://127.0.0.1:8280`) |
| `CARE_CART_PORT_FILE` | Optional: a file holding the port of the Cart copy that is serving |
| `CARE_SITE_URL` | Optional: the app's own address, for links in notifications (default `https://care.<domain>`) |
| `CARE_REMINDERS_CHECKIN` | Time of the Sunday check-in reminder (default `19:00`; also changeable on the page) |
| `CARE_REMINDERS_ENABLED`, `CARE_WEATHER_ENABLED` | Set to `false` to turn reminders or the weather tip off (default `true`) |
| `OSMOSIS_AUTH_URL` | Optional: where the sign-in page is, when not at `https://auth.<domain>/` |

There is no signing key or owner name to set: every login is checked by asking the sign-in service on the same
machine (`127.0.0.1:8209`).

The app listens on 127.0.0.1:8290 with its health check on 8291; put a web server with TLS in front.
Pushes to `master` build a release.

## Licence

MIT, see LICENSE.
