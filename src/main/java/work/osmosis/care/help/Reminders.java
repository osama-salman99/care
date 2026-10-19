package work.osmosis.care.help;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import work.osmosis.care.domain.RatingRepository;
import work.osmosis.care.domain.Setting;
import work.osmosis.care.domain.SettingRepository;
import work.osmosis.care.domain.Tick;
import work.osmosis.care.domain.TickRepository;
import work.osmosis.care.web.Routine;

/**
 * The pushes that make Care more than a list to remember to open. Three a day at most, and only when
 * there is something to say:
 * <ul>
 *   <li>morning — the steps that are not the same every day (the shampoo days, conditioner, Night cream
 *       tonight, the weekly chores, the four-week check), and gloves on a cold or windy day;</li>
 *   <li>bedtime — a bedtime step that is due and not ticked yet;</li>
 *   <li>Sunday evening — the weekly check-in, if this week has no answers yet.</li>
 * </ul>
 * Each is sent once a day, remembered in the settings so a restart doesn't send it twice, and not at all
 * if the service was down for more than two hours past its time (a morning list at 15:00 is just noise).
 */
@Component
public class Reminders {

    public static final ZoneId HOME = ZoneId.of("Europe/Amsterdam");
    public static final String SETTING_OFF = "reminders-off";
    static final String SITE = "https://care.example.test/";

    private final Routine routine;
    private final TickRepository ticks;
    private final RatingRepository ratings;
    private final SettingRepository settings;
    private final Weather weather;
    private final Ntfy ntfy;
    private final boolean enabled;
    private final LocalTime morning;
    private final LocalTime bedtime;
    private final LocalTime checkin;
    private final Clock clock = Clock.systemUTC();

    @Autowired
    public Reminders(Routine routine, TickRepository ticks, RatingRepository ratings, SettingRepository settings,
                     Weather weather, Ntfy ntfy,
                     @Value("${care.reminders.enabled:true}") boolean enabled,
                     @Value("${care.reminders.morning}") String morning,
                     @Value("${care.reminders.bedtime}") String bedtime,
                     @Value("${care.reminders.checkin}") String checkin) {
        this.routine = routine;
        this.ticks = ticks;
        this.ratings = ratings;
        this.settings = settings;
        this.weather = weather;
        this.ntfy = ntfy;
        this.enabled = enabled;
        this.morning = LocalTime.parse(morning);
        this.bedtime = LocalTime.parse(bedtime);
        this.checkin = LocalTime.parse(checkin);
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
        maybe("morning", morning, now, () -> morning(today));
        maybe("bedtime", bedtime, now, () -> bedtime(today));
        if (today.getDayOfWeek() == DayOfWeek.SUNDAY) {
            maybe("checkin", checkin, now, () -> checkin(today));
        }
    }

    private void maybe(String which, LocalTime at, ZonedDateTime now, java.util.function.Supplier<String[]> message) {
        LocalTime t = now.toLocalTime();
        String key = "reminder-" + which;
        String today = now.toLocalDate().toString();
        if (t.isBefore(at) || t.isAfter(at.plusHours(2)) || settings.findById(key).map(Setting::getValue).filter(today::equals).isPresent()) {
            return;
        }
        String[] m = message.get();
        if (m == null || ntfy.send(m[0], m[1], m[2])) {
            settings.save(new Setting(key, today));
        }
    }

    /** {title, body, click} for the morning push, or null when the day holds nothing out of the ordinary. */
    public String[] morning(LocalDate day) {
        List<Routine.Step> special = routine.due(day).stream().map(routine::step)
                .filter(s -> !s.everyDay() && !s.optional()).toList();
        List<String> lines = new ArrayList<>();
        line(lines, "In the shower", special, "shower");
        line(lines, "After the shower", special, "after");
        line(lines, "Today", special, "day");
        line(lines, "Tonight", special, "bed");
        Weather.Today w = weather.known(day);
        if (w != null && w.advice() != null) {
            lines.add(w.advice());
        }
        if (lines.isEmpty()) {
            return null;
        }
        return new String[] {"Care: today", String.join("\n", lines), SITE};
    }

    private static void line(List<String> lines, String label, List<Routine.Step> steps, String moment) {
        String these = steps.stream().filter(s -> s.moment().equals(moment)).map(Routine.Step::label).collect(Collectors.joining(", "));
        if (!these.isEmpty()) {
            lines.add(label + ": " + these + ".");
        }
    }

    /** {title, body, click} for a bedtime step still to do tonight, or null. */
    public String[] bedtime(LocalDate day) {
        Set<String> done = ticks.findByDoneOn(day).stream().map(Tick::getStepId).collect(Collectors.toSet());
        List<Routine.Step> left = routine.due(day).stream().filter(id -> !done.contains(id)).map(routine::step)
                .filter(s -> s.moment().equals("bed") && !s.optional()).toList();
        if (left.isEmpty()) {
            return null;
        }
        String names = left.stream().map(Routine.Step::title).collect(Collectors.joining(" and "));
        Function<String, String> how = id -> routine.plan().path("steps").valueStream()
                .filter(s -> s.path("id").asString().equals(id)).findFirst().map(s -> s.path("how").asString()).orElse("");
        return new String[] {"Care: " + names + " tonight", how.apply(left.get(0).id()), SITE};
    }

    /** {title, body, click} for the weekly check-in, or null when this week is already answered. */
    public String[] checkin(LocalDate day) {
        LocalDate monday = day.with(DayOfWeek.MONDAY);
        if (!ratings.findByWeekOf(monday).isEmpty()) {
            return null;
        }
        return new String[] {"Care: how was this week?",
                "Five quick taps: scalp, hair, skin, hands and face. It shows whether the routine is working.",
                SITE + "#checkin"};
    }
}
