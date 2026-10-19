package work.osmosis.care.help;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Today's weather in Dorp, for the one thing it changes: hands crack in the cold and the wind, so on
 * such a day the page and the morning push say to cream them before going out and to wear gloves.
 * Fetched from Open-Meteo at most once an hour; when it can't be reached there is simply no advice.
 */
@Component
public class Weather {

    /** At or below this the day counts as cold. */
    static final double COLD_C = 6;
    /** At or above this the day counts as windy. */
    static final double WINDY_KMH = 35;

    public record Today(LocalDate date, double minC, double maxC, double windKmh) {
        /** One line of advice, or null on a mild day. */
        public String advice() {
            boolean cold = minC <= COLD_C;
            boolean windy = windKmh >= WINDY_KMH;
            if (!cold && !windy) {
                return null;
            }
            String what = cold && windy ? "Cold and windy" : cold ? "Cold" : "Windy";
            return String.format("%s today (%d–%d °C, wind up to %d km/h): hand cream before going out, and gloves.",
                    what, Math.round(minC), Math.round(maxC), Math.round(windKmh));
        }
    }

    private static final Logger log = LoggerFactory.getLogger(Weather.class);

    private final boolean enabled;
    private final String url;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private volatile Today today;
    private volatile long fetchedAt;

    public Weather(@Value("${care.weather.enabled:true}") boolean enabled,
                   @Value("${care.weather.latitude}") double latitude,
                   @Value("${care.weather.longitude}") double longitude) {
        this.enabled = enabled;
        this.url = "https://api.open-meteo.com/v1/forecast?latitude=" + latitude + "&longitude=" + longitude
                + "&daily=temperature_2m_min,temperature_2m_max,wind_speed_10m_max&timezone=Europe%2FAmsterdam&forecast_days=1";
    }

    /** What is known about the day, without waiting on the network: null when nothing is known yet. */
    public Today known(LocalDate day) {
        Today t = today;
        return t != null && t.date().equals(day) ? t : null;
    }

    /** Fetches the day's forecast if the last fetch is over an hour old or for another day. */
    public Today refresh(LocalDate day) {
        if (!enabled) {
            return null;
        }
        if (known(day) != null && System.currentTimeMillis() - fetchedAt < Duration.ofHours(1).toMillis()) {
            return today;
        }
        try {
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                log.info("Weather: Open-Meteo answered {}", res.statusCode());
                return known(day);
            }
            JsonNode daily = new ObjectMapper().readTree(res.body()).path("daily");
            today = new Today(LocalDate.parse(daily.path("time").path(0).asString()),
                    daily.path("temperature_2m_min").path(0).asDouble(),
                    daily.path("temperature_2m_max").path(0).asDouble(),
                    daily.path("wind_speed_10m_max").path(0).asDouble());
            fetchedAt = System.currentTimeMillis();
        } catch (Exception e) {
            log.info("Weather: could not fetch the forecast: {}", e.toString());
        }
        return known(day);
    }
}
