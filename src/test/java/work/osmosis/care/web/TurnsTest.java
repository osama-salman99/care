package work.osmosis.care.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The shampoos take turns: a skip moves the wash to the next day, a wash by hand counts as that one's turn. */
class TurnsTest {

    static final LocalDate MON = LocalDate.of(2026, 12, 7);
    static final List<String> SHAMPOOS = List.of("one", "two", "three");

    final Map<LocalDate, Set<String>> done = new HashMap<>(), skipped = new HashMap<>(), added = new HashMap<>();

    void on(Map<LocalDate, Set<String>> m, int day, String id) {
        m.computeIfAbsent(MON.plusDays(day), k -> new LinkedHashSet<>()).add(id);
    }

    /** Which shampoo falls on each day from Monday, "-" for a rest day, with today that many days after Monday. */
    String week(int today, int days) {
        Map<LocalDate, Set<String>> plan = Turns.plan(MON.minusDays(30), MON, MON.plusDays(days - 1), MON.plusDays(today),
                d -> SHAMPOOS, new LinkedHashSet<>(SHAMPOOS), new Turns.History(done, skipped, added));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < days; i++) {
            Set<String> w = plan.get(MON.plusDays(i));
            out.append(i == 0 ? "" : " ").append(w.isEmpty() ? "-" : String.join("+", w));
        }
        return out.toString();
    }

    @Test
    void washesInTurnWithRestDaysAndAtMostThreeAWeek() {
        on(done, 0, "one");
        assertThat(week(1, 10)).isEqualTo("one - two - three - - one - two");
    }

    @Test
    void aSkippedWashMovesToTheNextDay() {
        on(done, 0, "one");
        on(skipped, 2, "two");
        assertThat(week(2, 8)).isEqualTo("one - - two - three - one");
    }

    @Test
    void aMissedDayGoneByIsARestDayAndTheWashComesToday() {
        on(done, 0, "one");
        assertThat(week(3, 6)).isEqualTo("one - - two - three");
    }

    @Test
    void aWashByHandTakesThatOnesTurnAndPushesTheNextBack() {
        on(done, 0, "one");
        on(done, 1, "three");
        assertThat(week(1, 8)).isEqualTo("one three - two - - - one");
    }

    @Test
    void aWashPutOnADayAheadByHandIsPlannedAroundToo() {
        on(done, 0, "one");
        on(added, 3, "three");
        assertThat(week(1, 8)).isEqualTo("one - two three - - - one");
    }
}
