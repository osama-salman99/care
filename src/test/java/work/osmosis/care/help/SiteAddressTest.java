package work.osmosis.care.help;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** The app's address comes from the site's domain unless one is given; no ntfy topic means no ntfy; no place, no weather. */
class SiteAddressTest {

    @Test
    void theAddressIsBuiltFromTheDomain() {
        assertEquals("https://care.example.test", new SiteAddress("", "example.test").url());
    }

    @Test
    void aGivenAddressWins() {
        assertEquals("https://routine.example.org", new SiteAddress("https://routine.example.org/", "example.test").url());
    }

    @Test
    void withoutATopicNothingIsSent() {
        assertFalse(new Ntfy("").send("Title", "Body", "https://care.example.test/"));
    }

    @Test
    void withoutAPlaceThereIsNoWeather() {
        assertNull(new Weather(true, "", "").refresh(java.time.LocalDate.now()));
    }
}
