# care

The scalp, hair and skin routine, day by day: what to do, when, with what, and whether it is working.

Page: https://care.example.test (behind the example.test sign-in).

## How it works

- **The routine** lives in `src/main/resources/routine.json`: the phases (treatment 7 Sep – 4 Oct 2026, then
  maintenance from 5 Oct, which starts by itself), the steps and the weekdays each is due on in each phase, the
  products, the notes and when to see a doctor. Changing the routine means editing that file and pushing.
- **Today** opens on today's steps, grouped by moment (in the shower, after it, during the day, at bedtime); the moment
  to look at now is marked, and bedtime takes over from nine in the evening. Tapping a step shows how to do it and its
  product. The week strip above picks another day; each day's ring fills as its steps are ticked. Steps
  that are optional (the scalp water rinse, the towel check) don't count towards the ring. Ticking works up to one day ahead.
- **Phone reminders** go to the fleet's ntfy topic, each at most once a day and only within two hours of its time, so a
  restart never sends a stale one:
  - 07:00, only on days with something beyond the everyday steps: that day's list, plus hand advice when it is cold
    (6 °C or below) or windy (35 km/h or more) where you live, from Open-Meteo.
  - 23:00, only when a bedtime step (Night cream) is due and not yet ticked.
  - Sunday 19:00, only when the week's check-in is still empty.
  They can be turned off at the foot of Today.
- **Running low / Add to Cart** puts the product on a "Care" list in Cart (cart.example.test), with the shop link as
  its note. Care signs itself in to Cart with the shared signing key; the list is made if it isn't there.
- **Check-in**: once a week, five problems (oily scalp, dry hair, dry skin, dry hands, shiny skin) each rated
  None / A little / Some / A lot. Below it, every week as a row of dots per problem, and whether the latest week is
  better or worse than the first; the four-week check on 5 Oct shows the same.
- **Plan** shows a whole week of either phase; **Products** what to buy and what is at home; **Notes** the advice by
  area and when to see a doctor.

## Running

Java 25, Spring Boot 4, auth-core and version-core as submodules. Ports 8290 (app) and 8291 (health), both on
localhost. Data in `./data` (H2). Settings under `care:` in `application.yml` (reminder times, Cart's address, the
weather location). Build with `./gradlew clean build --parallel`; pushes to `master` are released and deployed.
