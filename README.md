# care

Taking care of yourself, day by day: medicine and vitamins, teeth, scalp, hair and skin. What to do, when, with what, and whether it is working.

Page: https://care.example.test (behind the example.test sign-in).

## How it works

- **The routine** lives in `src/main/resources/routine.json`: the phases (treatment 7 Sep – 4 Oct 2026, then
  maintenance from 5 Oct, which starts by itself), the steps and the weekdays each is due on in each phase, the
  and the products. Changing the routine means editing that file and pushing.
- **Today** opens on today's steps, grouped by moment (in the morning, in the shower, after it, during the day, at bedtime); the moment
  to look at now is marked, and bedtime takes over from nine in the evening. Tapping a step shows how to do it and its
  product. The week strip above picks another day; each day's ring fills as its steps are ticked. Steps
  that are optional (the scalp water rinse) don't count towards the ring. Ticking works up to one day ahead.
  A step can also be skipped for the day (no product, or not today): it moves down with the done ones and
  leaves the ring; "Undo skip" puts it back, and ticking it marks it done after all. Once a day is over,
  whatever was left unticked shows as skipped too, but still counts as missed in that day's ring.
- **Phone reminder**: one push, to the fleet's ntfy topic, on Sunday at 19:00 when the week's check-in is still empty;
  sent once, and not at all if the service was down for more than two hours past that time. It can be turned off
  at the foot of Today.
- **Running low / Add to Cart** puts the product on a "Care" list in Cart (cart.example.test), with the shop name as
  its note. Care signs itself in to Cart with the shared signing key; the list is made if it isn't there.
- **Check-in**: once a week, five problems (oily scalp, dry hair, dry skin, dry hands, shiny skin) each rated
  None / A little / Some / A lot. Below it, every week as a row of dots per problem, and whether the latest week is
  better or worse than the first; the four-week check on 5 Oct shows the same.
- **Plan** shows a whole week of either phase; **Products** what to buy and what is at home.

## Running

Java 25, Spring Boot 4, auth-core and version-core as submodules. Ports 8290 (app) and 8291 (health), both on
localhost. Data in `./data` (H2). Settings under `care:` in `application.yml` (the check-in reminder time, Cart's address, the
weather location). Build with `./gradlew clean build --parallel`; pushes to `master` are released and deployed.
