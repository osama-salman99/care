package work.osmosis.care.help;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class HelpersTest {

    static final LocalDate DAY = LocalDate.of(2026, 9, 14);

    @Test
    void onlyAColdOrWindyDayGetsHandAdvice() {
        assertThat(new Weather.Today(DAY, 9, 15, 20).advice()).isNull();
        assertThat(new Weather.Today(DAY, 4, 9, 20).advice()).isEqualTo("Cold, 4–9 °C: hand cream and gloves.");
        assertThat(new Weather.Today(DAY, 10, 14, 48).advice()).startsWith("Windy, 10–14 °C");
        assertThat(new Weather.Today(DAY, 2, 6, 50).advice()).startsWith("Cold and windy, 2–6 °C");
    }

    @Test
    void pushTitlesAreFoldedToAscii() {
        // ntfy drops the whole push when the title is not ASCII.
        assertThat(Ntfy.ascii("Care: Crème – tonight · ✓")).isEqualTo("Care: Creme - tonight -");
    }
}
