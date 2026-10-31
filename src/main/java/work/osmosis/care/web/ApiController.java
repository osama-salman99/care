package work.osmosis.care.web;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import work.osmosis.care.domain.Added;
import work.osmosis.care.domain.AddedRepository;
import work.osmosis.care.domain.Rating;
import work.osmosis.care.domain.RatingRepository;
import work.osmosis.care.domain.Setting;
import work.osmosis.care.domain.SettingRepository;
import work.osmosis.care.domain.Skip;
import work.osmosis.care.domain.SkipRepository;
import work.osmosis.care.domain.Tick;
import work.osmosis.care.domain.TickRepository;
import work.osmosis.care.help.CartClient;
import work.osmosis.care.help.Reminders;
import work.osmosis.care.help.Weather;

/**
 * What the page reads and changes. A change answers with everything, so the page redraws from what the
 * server now holds. Which steps fall on which day is worked out here, from the same rules the reminders
 * use, so the page and the pushes can never disagree.
 */
@RestController
@Transactional
public class ApiController {

    /** How far back the page is sent days and ticks: the week strip, the history and the four-week check. */
    static final int DAYS_BACK = 120;
    /** How far ahead: next week, to see what is coming. */
    static final int DAYS_AHEAD = 14;

    private static final Logger log = LoggerFactory.getLogger(ApiController.class);

    private final Routine routine;
    private final TickRepository ticks;
    private final SkipRepository skips;
    private final AddedRepository added;
    private final RatingRepository ratings;
    private final SettingRepository settings;
    private final Weather weather;
    private final CartClient cart;
    private final Reminders reminders;
    private Clock clock = Clock.systemUTC();

    @Autowired
    public ApiController(Routine routine, TickRepository ticks, SkipRepository skips, AddedRepository added,
                         RatingRepository ratings, SettingRepository settings, Weather weather, CartClient cart, Reminders reminders) {
        this.routine = routine;
        this.ticks = ticks;
        this.skips = skips;
        this.added = added;
        this.ratings = ratings;
        this.settings = settings;
        this.weather = weather;
        this.cart = cart;
        this.reminders = reminders;
    }

    /** For tests: pretend it is another day. */
    public void useClock(Clock clock) { this.clock = clock; }

    private LocalDate today() { return LocalDate.now(clock.withZone(Reminders.HOME)); }

    @GetMapping("/api/care")
    @Transactional(readOnly = true)
    public Map<String, Object> everything() {
        ticks.flush();
        skips.flush();
        added.flush();
        ratings.flush();
        LocalDate today = today();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("today", today.toString());
        out.put("routine", routine.plan(today));
        var extra = added.findByAddedOnGreaterThanEqual(today.minusDays(DAYS_BACK));
        Map<LocalDate, Set<String>> extraOn = extra.stream()
                .collect(Collectors.groupingBy(Added::getAddedOn, Collectors.mapping(Added::getStepId, Collectors.toSet())));
        List<Map<String, Object>> days = new ArrayList<>();
        for (LocalDate d = today.minusDays(DAYS_BACK); !d.isAfter(today.plusDays(DAYS_AHEAD)); d = d.plusDays(1)) {
            String phase = routine.phase(d);
            if (phase != null) {
                days.add(Map.of("date", d.toString(), "phase", phase, "due", routine.due(d, extraOn.getOrDefault(d, Set.of()))));
            }
        }
        out.put("days", days);
        out.put("added", extra.stream()
                .map(a -> Map.of("date", a.getAddedOn().toString(), "step", a.getStepId()))
                .toList());
        out.put("ticks", ticks.findByDoneOnGreaterThanEqualOrderByDoneOnAscTickedAtAsc(today.minusDays(DAYS_BACK)).stream()
                .map(t -> Map.of("date", t.getDoneOn().toString(), "step", t.getStepId()))
                .toList());
        out.put("skips", skips.findBySkippedOnGreaterThanEqual(today.minusDays(DAYS_BACK)).stream()
                .map(k -> Map.of("date", k.getSkippedOn().toString(), "step", k.getStepId()))
                .toList());
        out.put("ratings", ratings.findAllByOrderByWeekOfAscQuestionAsc().stream()
                .map(r -> Map.of("week", r.getWeekOf().toString(), "question", r.getQuestion(), "score", r.getScore()))
                .toList());
        Weather.Today w = weather.known(today);
        out.put("weather", w == null || w.advice() == null ? null : w.advice());
        out.put("checkinReminder", !settings.existsById(Reminders.CHECKIN_OFF));
        out.put("checkinTime", reminders.checkinTime().toString());
        out.put("waiting", reminders.waiting(today));
        out.put("daily", reminders.dailyTexts());
        out.put("cartList", cart.listName());
        return out;
    }

    /** {date, step, done}: done true marks the step done that day, false takes it back. */
    @PutMapping("/api/ticks")
    public Map<String, Object> tick(@RequestBody Map<String, Object> body) {
        LocalDate date = day(body.get("date"));
        if (!(body.get("step") instanceof String id) || !routine.hasStep(id)) {
            throw bad("There is no such step in the routine.");
        }
        boolean done = !Boolean.FALSE.equals(body.get("done"));
        var existing = ticks.findByDoneOnAndStepId(date, id);
        if (done && existing.isEmpty()) {
            ticks.save(new Tick(date, id, Instant.now(clock)));
            skips.findBySkippedOnAndStepId(date, id).ifPresent(skips::delete);   // done after all
        } else if (!done) {
            existing.ifPresent(ticks::delete);
        }
        return everything();
    }

    /** {date, step, skipped}: skipped true leaves the step out that day (and clears a tick), false puts it back to do. */
    @PutMapping("/api/skips")
    public Map<String, Object> skip(@RequestBody Map<String, Object> body) {
        LocalDate date = day(body.get("date"));
        if (!(body.get("step") instanceof String id) || !routine.hasStep(id)) {
            throw bad("There is no such step in the routine.");
        }
        boolean skipped = !Boolean.FALSE.equals(body.get("skipped"));
        var existing = skips.findBySkippedOnAndStepId(date, id);
        if (skipped && existing.isEmpty()) {
            skips.save(new Skip(date, id));
            ticks.findByDoneOnAndStepId(date, id).ifPresent(ticks::delete);
        } else if (!skipped) {
            existing.ifPresent(skips::delete);
        }
        return everything();
    }

    /**
     * {date, step, added}: added true puts a step on a day it does not usually fall on, to tick like the others;
     * false takes it off again, with its tick or skip.
     */
    @PutMapping("/api/added")
    public Map<String, Object> add(@RequestBody Map<String, Object> body) {
        LocalDate date = day(body.get("date"));
        if (!(body.get("step") instanceof String id) || !routine.hasStep(id)) {
            throw bad("There is no such step in the routine.");
        }
        if (routine.phase(date) == null) {
            throw bad("The routine had not started that day.");
        }
        boolean on = !Boolean.FALSE.equals(body.get("added"));
        var existing = added.findByAddedOnAndStepId(date, id);
        if (on && existing.isEmpty()) {
            if (routine.due(date).contains(id)) {
                throw bad("That step is already on that day.");
            }
            added.save(new Added(date, id));
        } else if (!on && existing.isPresent()) {
            added.delete(existing.get());
            ticks.findByDoneOnAndStepId(date, id).ifPresent(ticks::delete);
            skips.findBySkippedOnAndStepId(date, id).ifPresent(skips::delete);
        }
        return everything();
    }

    /**
     * {step, title, moment, minutes, how, days: {phase: [1..7]}, until}: changes a step from today onward, so the
     * days before keep the schedule they had. {@code until} is the step's last day, for something taken for a while. A step set to one date (the four-week check) keeps its date.
     */
    @PutMapping("/api/steps")
    public Map<String, Object> changeStep(@RequestBody Map<String, Object> body) {
        LocalDate today = today();
        if (!(body.get("step") instanceof String id) || !routine.hasStep(id)) {
            throw bad("There is no such step in the routine.");
        }
        JsonNode now = routine.step(id, today);
        // Only before the routine began does a step not stand yet; then its latest version is the one to change.
        ObjectNode step = (ObjectNode) (now != null ? now : routine.step(id, LocalDate.MAX)).deepCopy();
        if (!(body.get("title") instanceof String title) || title.isBlank() || title.strip().length() > 60) {
            throw bad("A step needs a name of up to 60 letters.");
        }
        step.put("title", title.strip());
        if (!(body.get("moment") instanceof String moment) || !routine.hasMoment(moment)) {
            throw bad("Pick when in the day it is.");
        }
        step.put("moment", moment);
        Object how = body.get("how");
        if (how != null && (!(how instanceof String h) || h.strip().length() > 1000)) {
            throw bad("The instructions can be up to 1000 letters.");
        }
        if (how == null || ((String) how).isBlank()) {
            step.remove("how");
        } else {
            step.put("how", ((String) how).strip());
        }
        Object minutes = body.get("minutes");
        if (minutes != null && (!(minutes instanceof String m) || m.strip().length() > 20)) {
            throw bad("How long it takes is a few words, as 3–5 min.");
        }
        if (minutes == null || ((String) minutes).isBlank()) {
            step.remove("minutes");
        } else {
            step.put("minutes", ((String) minutes).strip());
        }
        Object until = body.get("until");
        if (until == null || "".equals(until)) {
            step.remove("until");
        } else {
            LocalDate last;
            try {
                last = LocalDate.parse(String.valueOf(until));
            } catch (DateTimeParseException e) {
                throw bad("The last day is a date, as 2026-09-28.");
            }
            if (last.isBefore(today.minusDays(1))) {
                throw bad("The last day can't be before yesterday: past days keep the schedule they had.");
            }
            step.put("until", last.toString());
        }
        if (!step.has("on")) {
            if (!(body.get("days") instanceof Map<?, ?> days)) {
                throw bad("Pick the days for each phase.");
            }
            ObjectNode out = step.putObject("days");
            for (String phase : routine.phases()) {
                Object list = days.get(phase);
                if (list == null) {
                    list = List.of();
                }
                if (!(list instanceof List<?> raw)) {
                    throw bad("The days of a phase are a list.");
                }
                java.util.TreeSet<Integer> picked = new java.util.TreeSet<>();
                for (Object d : raw) {
                    if (!(d instanceof Integer n) || n < 1 || n > 7) {
                        throw bad("A day runs from 1 (Monday) to 7 (Sunday).");
                    }
                    picked.add(n);
                }
                ArrayNode a = out.putArray(phase);
                picked.forEach(a::add);
            }
            for (Object phase : days.keySet()) {
                if (!routine.phases().contains(String.valueOf(phase))) {
                    throw bad("There is no such phase.");
                }
            }
        }
        routine.change(id, today, step);
        log.info("Step {} changed from {}", id, today);
        return everything();
    }

    /** {week (a Monday), question, score}: how bad a problem was that week; a null score clears the answer. */
    @PutMapping("/api/ratings")
    public Map<String, Object> rate(@RequestBody Map<String, Object> body) {
        LocalDate week = day(body.get("week"));
        if (week.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw bad("A week is given by its Monday.");
        }
        if (!(body.get("question") instanceof String q) || !routine.hasQuestion(q)) {
            throw bad("There is no such question in the check-in.");
        }
        var existing = ratings.findByWeekOfAndQuestion(week, q);
        Object raw = body.get("score");
        if (raw == null) {
            existing.ifPresent(ratings::delete);
            return everything();
        }
        if (!(raw instanceof Number n) || n.intValue() != n.doubleValue() || n.intValue() < 0 || n.intValue() >= routine.scale()) {
            throw bad("An answer runs from 0 to " + (routine.scale() - 1) + ".");
        }
        existing.ifPresentOrElse(r -> r.setScore(n.intValue()), () -> ratings.save(new Rating(week, q, n.intValue())));
        return everything();
    }

    /**
     * {inCart: [product ids], bought: [product ids]}: the products still to buy in Cart, so the page shows them
     * as already added, and the ones ticked off there, so the page counts them as at home.
     */
    @GetMapping("/api/cart")
    public Map<String, Object> inCart() {
        CartClient.Shopping shop;
        try {
            shop = cart.shopping();
        } catch (Exception e) {
            log.warn("Could not read Cart: {}", e.toString());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Cart could not be reached.");
        }
        List<String> ids = new ArrayList<>();
        List<String> bought = new ArrayList<>();
        for (JsonNode p : routine.products()) {
            String name = p.path("name").asString().toLowerCase();
            if (shop.open().contains(name)) {
                ids.add(p.path("id").asString());
            } else if (shop.bought().contains(name)) {
                bought.add(p.path("id").asString());
            }
        }
        return Map.of("inCart", ids, "bought", bought);
    }

    /** {product}: it is running low, so it goes on Cart's list, with the shop as the note. */
    @PostMapping("/api/cart")
    public Map<String, Object> toCart(@RequestBody Map<String, Object> body) {
        JsonNode product = null;
        for (JsonNode p : routine.products()) {
            if (p.path("id").asString().equals(body.get("product"))) {
                product = p;
            }
        }
        if (product == null) {
            throw bad("There is no such product.");
        }
        String note = product.has("shop") ? product.path("shop").asString() : null;
        try {
            cart.add(product.path("name").asString(), note);
        } catch (Exception e) {
            log.warn("Could not add {} to Cart: {}", product.path("id").asString(), e.toString());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Cart could not be reached. Try again in a minute.");
        }
        return Map.of("added", product.path("name").asString(), "list", cart.listName());
    }

    /** {checkinReminder: true/false, checkinTime: "HH:MM"}: the Sunday check-in reminder on or off, and when. */
    @PutMapping("/api/settings")
    public Map<String, Object> settings(@RequestBody Map<String, Object> body) {
        if (body.get("checkinReminder") instanceof Boolean on) {
            if (on) {
                settings.deleteById(Reminders.CHECKIN_OFF);
            } else {
                settings.save(new Setting(Reminders.CHECKIN_OFF, "true"));
            }
        }
        if (body.containsKey("checkinTime")) {
            LocalTime at;
            try {
                at = LocalTime.parse(String.valueOf(body.get("checkinTime")));
            } catch (java.time.format.DateTimeParseException e) {
                throw bad("A time looks like 19:00.");
            }
            settings.save(new Setting(Reminders.CHECKIN_TIME, at.withSecond(0).withNano(0).toString()));
        }
        return everything();
    }

    /** The token the page needs before it may change anything, as on the fleet's other pages. */
    @GetMapping("/api/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
    }

    /** A day that can be changed: not in the future (a day ahead is allowed for a phone a little ahead), not long gone. */
    private LocalDate day(Object raw) {
        LocalDate today = today();
        LocalDate d;
        try {
            d = LocalDate.parse(String.valueOf(raw));
        } catch (DateTimeParseException e) {
            throw bad("A day is needed, as 2026-09-14.");
        }
        if (d.isAfter(today.plusDays(1))) {
            throw bad("That day has not come yet.");
        }
        if (d.isBefore(today.minusDays(DAYS_BACK))) {
            throw bad("That day is too long ago to change.");
        }
        return d;
    }

    private static ResponseStatusException bad(String why) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, why);
    }
}
