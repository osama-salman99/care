package work.osmosis.care;

import static org.assertj.core.api.Assertions.assertThat;

import eu.osmosis.auth.core.SsoCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A refused change says why ("A name is needed."), through the real server and its error page, so the page can
 * show it. MockMvc never reaches the error page, so this needs a running server. Boot 4 stopped reading
 * server.error.include-message; with only that set, every refusal came back without its reason.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:${random.uuid};DB_CLOSE_DELAY=-1",
        "management.server.port=0",
        "care.reminders.enabled=false",
        "care.weather.enabled=false",
        "care.cart.url=http://127.0.0.1:1",
        "care.cart.port-file=/nonexistent"
})
class RefusalMessageTest {

    static final FakeAuthServer AUTH = FakeAuthServer.start("test-signing-key");

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }

    @AfterAll
    static void stop() {
        AUTH.close();
    }

    @LocalServerPort
    int port;

    @Test
    void aRefusedChangeSaysWhy() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        String cookie = SsoCookie.NAME + "=" + SsoCookie.mint("test-signing-key", "owner", System.currentTimeMillis() / 1000 + 600);
        HttpResponse<String> token = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/csrf"))
                .header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(token.statusCode()).isEqualTo(200);
        String session = token.headers().allValues("Set-Cookie").stream()
                .map(c -> c.split(";", 2)[0]).filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElse(null);
        if (session != null) {
            cookie += "; " + session;
        }
        JsonNode csrf = JsonMapper.builder().build().readTree(token.body());

        HttpResponse<String> refused = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/routine/products"))
                .header("Cookie", cookie).header(csrf.path("headerName").asString(), csrf.path("token").asString())
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString("{\"name\":\"\"}")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(refused.statusCode()).isEqualTo(400);
        String message = JsonMapper.builder().build().readTree(refused.body()).path("message").asString("");
        assertThat(message).as("the reason in " + refused.body()).isNotBlank();
    }
}
