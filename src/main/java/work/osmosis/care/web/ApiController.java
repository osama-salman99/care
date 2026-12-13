package work.osmosis.care.web;

import eu.osmosis.auth.core.RequiresPrivilege;
import eu.osmosis.auth.core.SsoCookie;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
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
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
 * use, so the page and the pushes can never disagree. Changing anything needs care:edit; reading needs
 * care:view.
 */
@RestController
@Transactional
@RequiresPrivilege("care:edit")
public class ApiController {

    /** How far back the page is sent days and ticks: the week strip, the history and the four-week check. */
    static final int DAYS_BACK = 120;
    /** How far ahead: next week, to see what is coming. */
    static final int DAYS_AHEAD = 14;

    private static final Logger log = LoggerFactory.getLogger(ApiController.class);

    private final Routine routine;
    private final Edits edits;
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
    public ApiController(Routine routine, Edits edits, TickRepository ticks, SkipRepository skips, AddedRepository added,
                         RatingRepository ratings, SettingRepository settings, Weather weather, CartClient cart, Reminders reminders) {
        this.routine = routine;
        this.edits = edits;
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

    private LocalDate today() { return Reminders.careDay(ZonedDateTime.now(clock.withZone(Reminders.HOME))); }

    @GetMapping("/api/care")
    @Transactional(readOnly = true)
    @RequiresPrivilege("care:view")
    public Map<String, Object> everything() {
        ticks.flush();
        skips.flush();
        added.flush();
        ratings.flush();
        LocalDate today = today();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("today", today.toString());
        out.put("routine", routine.plan(today));
        out.put("kinds", Kinds.ALL);
        var extra = added.findByAddedOnGreaterThanEqual(today.minusDays(DAYS_BACK));
        Map<LocalDate, Set<String>> extraOn = extra.stream()
                .collect(Collectors.groupingBy(Added::getAddedOn, Collectors.mapping(Added::getStepId, Collectors.toSet())));
        List<Map<String, Object>> days = new ArrayList<>();
        routine.due(today.minusDays(DAYS_BACK), today.plusDays(DAYS_AHEAD), today, extraOn).forEach((d, due) ->
                days.add(Map.of("date", d.toString(), "phase", routine.phase(d), "due", due)));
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
        Weather.Today w = weather.known(LocalDate.now(clock.withZone(Reminders.HOME)));
        out.put("weather", w == null ? null : w.advice(routine.weather()));
        out.put("checkinReminder", !settings.existsById(Reminders.CHECKIN_OFF));
        out.put("checkinTime", reminders.checkinTime().toString());
        out.put("waiting", reminders.waiting(today));
        out.put("daily", reminders.dailyTexts(today));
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
     * {date, step, added, done}: added true puts a step on a day it does not usually fall on. On today or a day gone
     * by it comes ticked: a step is added to that day because it was done, not to be skipped. done false leaves it to
     * tick even then (the page sends it for a step whose moment today is still to come, like tonight's shower). On a
     * day still to come it is always left to tick. False takes it off again, with its tick or skip.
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
            if (routine.due(date, Set.of(), today()).contains(id)) {
                throw bad("That step is already on that day.");
            }
            added.save(new Added(date, id));
            if (!Boolean.FALSE.equals(body.get("done")) && !date.isAfter(today()) && ticks.findByDoneOnAndStepId(date, id).isEmpty()) {
                ticks.save(new Tick(date, id, Instant.now(clock)));
            }
        } else if (!on && existing.isPresent()) {
            added.delete(existing.get());
            ticks.findByDoneOnAndStepId(date, id).ifPresent(ticks::delete);
            skips.findBySkippedOnAndStepId(date, id).ifPresent(skips::delete);
        }
        return everything();
    }

    /**
     * {id, field: value …}: changes an item of any part of the routine (see {@link Kinds}), or adds one when there
     * is no id. A step changes from today onward, so the days before keep the schedule they had.
     */
    @PutMapping("/api/routine/{kind}")
    public Map<String, Object> saveItem(@PathVariable String kind, @RequestBody Map<String, Object> body) {
        LocalDate today = today();
        String id = edits.save(kind, body, today);
        log.info("Routine {} {} changed from {}", kind, id, today);
        return everything();
    }

    /** Takes an item away; a step ends yesterday instead, so the days it was on keep it. */
    @DeleteMapping("/api/routine/{kind}/{id}")
    public Map<String, Object> removeItem(@PathVariable String kind, @PathVariable String id) {
        LocalDate today = today();
        edits.remove(kind, id, today);
        log.info("Routine {} {} taken away from {}", kind, id, today);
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
    @RequiresPrivilege("care:view")
    public Map<String, Object> inCart(@CookieValue(name = SsoCookie.NAME, required = false) String sso) {
        CartClient.Shopping shop;
        try {
            shop = cart.shopping(sso);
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

    /**
     * {product}: it is running low, so it goes on Cart's list, with the shop as the note. Only the routine's own
     * products, by name, onto the one Care list, so care:edit (the class's) is enough.
     */
    @PostMapping("/api/cart")
    public Map<String, Object> toCart(@RequestBody Map<String, Object> body,
                                      @CookieValue(name = SsoCookie.NAME, required = false) String sso) {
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
            cart.add(sso, product.path("name").asString(), note);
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

    /** The token the page needs before it may change anything, */
    @GetMapping("/api/csrf")
    @RequiresPrivilege("care:*")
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
