package work.osmosis.care.help;

import java.time.Clock;
import java.time.Duration;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import work.osmosis.care.domain.RatingRepository;
import work.osmosis.care.domain.Setting;
import work.osmosis.care.domain.SettingRepository;
import work.osmosis.care.domain.SkipRepository;
import work.osmosis.care.domain.TickRepository;
import work.osmosis.care.web.Routine;

/**
 * Care's notifications: one for each step that has a reminder time, on the days it falls on, only while that
 * day's step is still neither ticked nor skipped; and on Sunday evening the weekly check-in,
 * if this week has no answers yet. Each is sent once a day, remembered in the settings so a restart doesn't send it
 * twice, and not at all if the service was down for more than two hours past its time. The scheduler also keeps today's weather fresh
 * for the page.
 */
@Component
public class Reminders {

    /** The time zone the routine's times are in: the setting care.zone (CARE_ZONE), else the server's own. */
    public static final ZoneId HOME = zone();
    /** A day in Care runs from six in the morning to six the next morning, so a late night still counts as the evening before. */
    public static final LocalTime DAY_STARTS = LocalTime.of(6, 0);
    public static final String CHECKIN_OFF = "checkin-off";
    public static final String CHECKIN_TIME = "checkin-time";

    static ZoneId zone() {
        String z = System.getProperty("care.zone", System.getenv().getOrDefault("CARE_ZONE", ""));
        return z.isBlank() ? ZoneId.systemDefault() : ZoneId.of(z);
    }

    private final String site;
    private final RatingRepository ratings;
    private final TickRepository ticks;
    private final SkipRepository skips;
    private final Routine routine;
    private final SettingRepository settings;
    private final Weather weather;
    private final WebPush push;
    private final Ntfy ntfy;
    private final JobLock lock;
    private final boolean enabled;
    private final LocalTime checkin;
    private final Clock clock = Clock.systemUTC();

    @Autowired
    public Reminders(RatingRepository ratings, TickRepository ticks, SkipRepository skips, Routine routine,
                     SettingRepository settings, Weather weather, WebPush push, Ntfy ntfy, JobLock lock,
                     @Value("${care.reminders.enabled:true}") boolean enabled,
                     @Value("${care.reminders.checkin}") String checkin, SiteAddress site) {
        this.site = site.url() + "/";
        this.ratings = ratings;
        this.ticks = ticks;
        this.skips = skips;
        this.routine = routine;
        this.settings = settings;
        this.weather = weather;
        this.push = push;
        this.ntfy = ntfy;
        this.lock = lock;
        this.enabled = enabled;
        this.checkin = LocalTime.parse(checkin);
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 5_000)
    @Transactional
    public void run() {
        // While a deploy runs two copies, only the one holding the lock sends; the other sees it marked sent.
        if (enabled && lock.take("reminders")) {
            runAt(ZonedDateTime.now(clock.withZone(HOME)));
        }
    }

    /** The day {@code now} (local time) belongs to: before six in the morning it is still the day before. */
    public static LocalDate careDay(ZonedDateTime now) {
        LocalDateTime local = now.toLocalDateTime();
        return local.toLocalTime().isBefore(DAY_STARTS) ? local.toLocalDate().minusDays(1) : local.toLocalDate();
    }

    /** Seconds from six in the morning to {@code t}, so 01:00 comes after 23:00 within a day. */
    static int intoDay(LocalTime t) {
        return Math.floorMod(t.toSecondOfDay() - DAY_STARTS.toSecondOfDay(), 24 * 60 * 60);
    }

    /** One pass of the scheduler as if it were {@code now} (local time). */
    @Transactional
    public void runAt(ZonedDateTime now) {
        LocalDate today = careDay(now);
        weather.refresh(now.toLocalDate());
        for (Daily d : daily(today)) {
            maybe(d.which(), d.at(), now, () -> step(today, d.title(), d.hint(), d.steps()));
        }
        if (today.getDayOfWeek() == DayOfWeek.SUNDAY && !settings.existsById(CHECKIN_OFF)) {
            maybe("checkin", checkinTime(), now, () -> checkin(today));
        }
    }

    /** When on Sundays the check-in reminder goes out: the time picked on the page, else the configured one. */
    public LocalTime checkinTime() {
        return settings.findById(CHECKIN_TIME).map(x -> LocalTime.parse(x.getValue())).orElse(checkin);
    }

    /**
     * One of the daily reminders: its tag (the step's id, which the page uses to clear it when ticked), its time, the
     * item as its title (iOS already adds "from Care" under it), when in the day it is for, and the steps it waits on.
     */
    record Daily(String which, LocalTime at, String title, String hint, String... steps) {}

    /** The steps with a reminder time, as they stand that day: the title and text default to the name and the time of day. */
    private List<Daily> daily(LocalDate day) {
        List<Daily> out = new ArrayList<>();
        for (JsonNode s : routine.steps(day)) {
            if (!s.has("remind")) {
                continue;
            }
            String id = s.path("id").asString();
            String title = s.path("remindTitle").asString("");
            String hint = s.path("remindBody").asString("");
            out.add(new Daily(id, LocalTime.parse(s.path("remind").asString()),
                    title.isEmpty() ? s.path("title").asString() : title,
                    hint.isEmpty() ? routine.momentName(s.path("moment").asString()) : hint, id));
        }
        return out;
    }

    /**
     * What each daily reminder says and when it is due, {title, body, at} by its tag (the step's id): the page's bell
     * sends it again from these, and neither the page nor the phone shows one before its time.
     */
    public Map<String, Map<String, String>> dailyTexts(LocalDate day) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (Daily d : daily(day)) {
            out.put(d.which(), Map.of("title", d.title(), "body", d.hint(), "at", d.at().toString()));
        }
        return out;
    }

    /**
     * Today's daily reminders that went out and whose steps are not all ticked or skipped yet, as {tag, title, body,
     * url, steps}. The home-screen app puts these back in the notifications panel when it closes, since opening
     * it can clear them there.
     */
    public List<Map<String, Object>> waiting(LocalDate today) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Daily d : daily(today)) {
            boolean sent = settings.findById("reminder-" + d.which()).map(Setting::getValue).filter(today.toString()::equals).isPresent();
            String[] m = sent ? step(today, d.title(), d.hint(), d.steps()) : null;
            if (m != null) {
                out.add(Map.of("tag", d.which(), "title", m[0], "body", m[1], "url", m[2], "steps", List.of(d.steps())));
            }
        }
        return out;
    }

    private void maybe(String which, LocalTime at, ZonedDateTime now, java.util.function.Supplier<String[]> message) {
        int late = intoDay(now.toLocalTime()) - intoDay(at);
        String key = "reminder-" + which;
        String today = careDay(now).toString();
        // Within two hours of its time, and the same day (which ends at six in the morning): a 23:00 one can go until 01:00.
        if (late < 0 || late > Duration.ofHours(2).toSeconds() || settings.findById(key).map(Setting::getValue).filter(today::equals).isPresent()) {
            return;
        }
        String[] m = message.get();
        if (m == null || notify(which, m)) {
            settings.save(new Setting(key, today));
        }
    }

    /**
     * Straight to the home-screen app when the phone has signed up there; through ntfy only until it has, so no
     * reminder is lost in between.
     */
    private boolean notify(String which, String[] m) {
        return push.send(m[0], m[1], m[2], which) || ntfy.send(m[0], m[1], m[2]);
    }

    /**
     * {title, body, click} for a daily step reminder, or null when none of its steps falls on that day or all of
     * them are already ticked or skipped. A tap opens Today with that step at the top, ready to tick or skip.
     */
    public String[] step(LocalDate day, String title, String hint, String... stepIds) {
        List<String> due = routine.due(day);
        for (String id : stepIds) {
            if (due.contains(id) && ticks.findByDoneOnAndStepId(day, id).isEmpty()
                    && skips.findBySkippedOnAndStepId(day, id).isEmpty()) {
                return new String[] {title, hint, site + "#do=" + id};
            }
        }
        return null;
    }

    /** {title, body, click} for the weekly check-in, or null once every question of this week has an answer. */
    public String[] checkin(LocalDate day) {
        LocalDate monday = day.with(DayOfWeek.MONDAY);
        Set<String> open = new HashSet<>(routine.questions());
        ratings.findByWeekOf(monday).forEach(r -> open.remove(r.getQuestion()));
        if (open.isEmpty()) {
            return null;
        }
        return new String[] {"Care: how was this week?",
                open.size() == 1 ? "One question left." : open.size() + " questions left.",
                site + "#checkin"};
    }
}
