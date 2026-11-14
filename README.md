# care

Taking care of yourself, day by day: medicine and vitamins, teeth, scalp, hair and skin. What to do, when, with what, and whether it is working.

Page: https://care.example.test (behind the example.test sign-in).

Who may do what: the owner everything; anyone else only what osmosis-auth gives them. Any `care:`
privilege opens the page; `care:view` reads the routine, what Cart holds of it and the notification key,
`care:edit` makes every change: ticks, skips, the routine setup, check-in answers, settings, a phone's
notification sign-up, and "Add to Cart" (only the routine's own products, onto Cart's "Care" list).
Someone holding no `care:` privilege sees a "no access" page. The service worker, manifest and icons stay public.

## How it works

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
  that are optional (the scalp water rinse) don't count towards the ring. Ticking works up to one day ahead.
  A step can also be skipped for the day (no product, or not today): it moves down with the done ones;
  "Undo skip" puts it back, and ticking it marks it done after all. Once a day is over, whatever was left
  unticked shows as skipped too. Skipped steps, either kind, count as missed in the day's ring.
  The "Add a step" card at the bottom puts a step from another weekday on that day too (the scalp scrub on a Tuesday,
  say), or one with no fixed days at all (shampoo, when needed): it joins its moment and the day's ring like the day's own steps, and "Remove" takes it off again.
- **Phone reminders**: each step with a reminder time gets a notification at that time (now 07:00 for multivitamin, omega-3,
  vitamin and the morning lip balm, 23:00 for the evening one), titled with the step and its time of day underneath, each only while
  its step is still neither ticked nor skipped; on Sunday at 19:00 (or the time set on Check-in) the
  week's check-in when it is still empty. Each is sent once a day, and not at all if the service was down for more
  than two hours past its time. Ticking or skipping an item takes its notification away, and so does its day ending (at the next reminder or when the app is next opened); tapping one opens the app and leaves it there; every item still to do today has a small
  bell that puts a notification for it in the panel when there is none (only the items above are sent on their own); a step with a
  reminder time has no bell before that time, and nothing for it stays in the panel or comes back before then. Opening the app can clear its notifications, so when it closes it puts back today's
  daily reminders that are still to do, and takes away those that are done or skipped. They have no off switch in the app; the Sunday check-in reminder has one, with its time, at the foot of Check-in.
- **Notifications** go straight to the home-screen app (standard Web Push, through Apple's push service, encrypted
  so only the phone can read them), with no sound or vibration. Each time the home-screen app opens it checks: if
  they are on, it makes sure the phone is still signed up; if not, it shows a "Turn on" banner (iOS only shows its
  permission prompt after a tap). A new sign-up gets a first notification at once. Until a phone has signed up,
  the reminder goes to the fleet's ntfy topic instead. A browser tab never asks: on iOS only the home-screen app
  can get notifications. Whether the text shows on the lock screen is the phone's setting (Settings › Notifications
  › Care › Show Previews › When Unlocked).
- **Running low / Add to Cart** puts the product on a "Care" list in Cart (cart.example.test), with the shop name as
  its note. Care signs itself in to Cart with the shared signing key; the list is made if it isn't there.
- **Check-in**: once a week, five problems (oily scalp, dry hair, dry skin, dry hands, shiny skin) each rated
  None / A little / Some / A lot. Below it, every week as a row of dots per problem, and whether the latest week is
  better or worse than the first; the four-week check on 5 Oct shows the same.
- **Plan** shows a whole week of either phase; **Products** what to buy and what is at home; a product ticked off in Cart counts as at home.

## Running

Java 25, Spring Boot 4, auth-core and version-core as submodules. Ports 8290 (app) and 8291 (health), both on
localhost. Data in the VPS's PostgreSQL (database `care`; tests use in-memory H2). Settings under `care:` in `application.yml` (the reminder times, Cart's address, the
weather location). Build with `./gradlew clean build --parallel`; pushes to `master` are released and deployed.
