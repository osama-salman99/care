package work.osmosis.care.help;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class HelpersTest {

    static final LocalDate DAY = LocalDate.of(2026, 9, 14);
    static final JsonNode TIP = new ObjectMapper().readTree("{\"cold\":6,\"windy\":35,\"say\":\"hand cream and gloves\"}");

    @Test
    void onlyAColdOrWindyDayGetsHandAdvice() {
        assertThat(new Weather.Today(DAY, 9, 15, 20).advice(TIP)).isNull();
        assertThat(new Weather.Today(DAY, 4, 9, 20).advice(TIP)).isEqualTo("Cold, 4–9 °C: hand cream and gloves.");
        assertThat(new Weather.Today(DAY, 10, 14, 48).advice(TIP)).startsWith("Windy, 10–14 °C");
        assertThat(new Weather.Today(DAY, 2, 6, 50).advice(TIP)).startsWith("Cold and windy, 2–6 °C");
    }

    @Test
    void pushTitlesAreFoldedToAscii() {
        // ntfy drops the whole push when the title is not ASCII.
        assertThat(Ntfy.ascii("Care: Crème – tonight · ✓")).isEqualTo("Care: Creme - tonight -");
    }
}
