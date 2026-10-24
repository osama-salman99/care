package work.osmosis.care.help;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import work.osmosis.care.domain.RatingRepository;
import work.osmosis.care.domain.Setting;
import work.osmosis.care.domain.SettingRepository;
import work.osmosis.care.domain.SkipRepository;
import work.osmosis.care.domain.TickRepository;
import work.osmosis.care.web.Routine;

/**
 * Care's notifications: every day, the multivitamin, the vitamins (omega-3 and vitamin) and the lip balm, morning and bedtime,
 * each only while that day's step is still neither ticked nor skipped; and on Sunday evening the weekly check-in,
 * if this week has no answers yet. Each is sent once a day, remembered in the settings so a restart doesn't send it
 * twice, and not at all if the service was down for more than two hours past its time. The scheduler also keeps today's weather fresh
 * for the page.
 */
@Component
public class Reminders {

    public static final ZoneId HOME = ZoneId.of("Europe/Amsterdam");
    public static final String SETTING_OFF = "reminders-off";
    static final String SITE = "https://care.example.test/";

    private final RatingRepository ratings;
    private final TickRepository ticks;
    private final SkipRepository skips;
    private final Routine routine;
    private final SettingRepository settings;
    private final Weather weather;
    private final WebPush push;
    private final Ntfy ntfy;
    private final boolean enabled;
    private final LocalTime checkin;
    private final LocalTime morning;
    private final LocalTime bedtime;
    private final Clock clock = Clock.systemUTC();

    @Autowired
    public Reminders(RatingRepository ratings, TickRepository ticks, SkipRepository skips, Routine routine,
                     SettingRepository settings, Weather weather, WebPush push, Ntfy ntfy,
                     @Value("${care.reminders.enabled:true}") boolean enabled,
                     @Value("${care.reminders.checkin}") String checkin,
                     @Value("${care.reminders.morning}") String morning,
                     @Value("${care.reminders.bedtime}") String bedtime) {
        this.ratings = ratings;
        this.ticks = ticks;
        this.skips = skips;
        this.routine = routine;
        this.settings = settings;
        this.weather = weather;
        this.push = push;
        this.ntfy = ntfy;
        this.enabled = enabled;
        this.checkin = LocalTime.parse(checkin);
        this.morning = LocalTime.parse(morning);
        this.bedtime = LocalTime.parse(bedtime);
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 5_000)
    @Transactional
    public void run() {
        if (enabled) {
            runAt(ZonedDateTime.now(clock.withZone(HOME)));
        }
    }

    /** One pass of the scheduler as if it were {@code now} (Amsterdam time). */
    @Transactional
    public void runAt(ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        weather.refresh(today);
        if (settings.existsById(SETTING_OFF)) {
            return;
        }
        for (Daily d : daily()) {
            maybe(d.which(), d.at(), now, () -> step(today, d.title(), d.body(), d.steps()));
        }
        if (today.getDayOfWeek() == DayOfWeek.SUNDAY) {
            maybe("checkin", checkin, now, () -> checkin(today));
        }
    }

    /** One of the daily reminders: its tag, its time, its words, and the steps it waits on. */
    record Daily(String which, LocalTime at, String title, String body, String... steps) {}

    private List<Daily> daily() {
        return List.of(
                new Daily("multivitamin", morning, "Care: multivitamin", "Time for your multivitamin.", "multivitamin"),
                new Daily("vitamins", morning, "Care: Omega-3 and vitamin", "Time for your vitamins.", "omega3", "vitamin"),
                new Daily("lipam", morning, "Care: lip balm", "Morning lip balm.", "lipam"),
                new Daily("lippm", bedtime, "Care: lip balm", "Lip balm before bed.", "lippm"));
    }

    /**
     * Today's daily reminders that went out and whose steps are not all ticked or skipped yet, as {tag, title, body,
     * url, steps}. The home-screen app puts these back in the notifications panel when it closes, since opening
     * it can clear them there.
     */
    public List<Map<String, Object>> waiting(LocalDate today) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Daily d : daily()) {
            boolean sent = settings.findById("reminder-" + d.which()).map(Setting::getValue).filter(today.toString()::equals).isPresent();
            String[] m = sent ? step(today, d.title(), d.body(), d.steps()) : null;
            if (m != null) {
                out.add(Map.of("tag", d.which(), "title", m[0], "body", m[1], "url", m[2], "steps", List.of(d.steps())));
            }
        }
        return out;
    }

    private void maybe(String which, LocalTime at, ZonedDateTime now, java.util.function.Supplier<String[]> message) {
        LocalTime t = now.toLocalTime();
        String key = "reminder-" + which;
        String today = now.toLocalDate().toString();
        if (t.isBefore(at) || t.isAfter(at.plusHours(2)) || settings.findById(key).map(Setting::getValue).filter(today::equals).isPresent()) {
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
     * them are already ticked or skipped. With several steps, the body names the ones still to do.
     */
    public String[] step(LocalDate day, String title, String body, String... stepIds) {
        List<String> due = routine.due(day);
        List<String> left = new ArrayList<>();
        for (String id : stepIds) {
            if (due.contains(id) && ticks.findByDoneOnAndStepId(day, id).isEmpty()
                    && skips.findBySkippedOnAndStepId(day, id).isEmpty()) {
                left.add(routine.title(id));
            }
        }
        if (left.isEmpty()) {
            return null;
        }
        return new String[] {title, left.size() < stepIds.length ? left.getFirst() + "." : body, SITE};
    }

    /** {title, body, click} for the weekly check-in, or null when this week is already answered. */
    public String[] checkin(LocalDate day) {
        LocalDate monday = day.with(DayOfWeek.MONDAY);
        if (!ratings.findByWeekOf(monday).isEmpty()) {
            return null;
        }
        return new String[] {"Care: how was this week?",
                "Five taps.",
                SITE + "#checkin"};
    }
}
