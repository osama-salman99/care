package work.osmosis.care;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Care holds no signing key, so it reaches Cart with the login of the person using it: exactly their
 * {@code osmosis_sso} cookie, never their other cookies. A login Cart refuses is said plainly (502).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:${random.uuid};DB_CLOSE_DELAY=-1",
        "management.server.port=0",
        "care.reminders.enabled=false",
        "care.weather.enabled=false",
        "care.cart.port-file=/nonexistent"
})
@AutoConfigureMockMvc
class CartHandOffTest {

    static final String KEY = "cart-hand-off-key";
    static final FakeAuthServer AUTH = FakeAuthServer.start(KEY);
    static final HttpServer CART = fakeCart();
    static final List<String> COOKIES = new CopyOnWriteArrayList<>();
    static volatile int refuseWith = 0;

    static final String OWNER = TestCookies.v1(KEY, "owner", TestCookies.inAnHour());

    @DynamicPropertySource
    static void wiring(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
        registry.add("care.cart.url", () -> "http://127.0.0.1:" + CART.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        AUTH.close();
        CART.stop(0);
    }

    @Autowired
    MockMvc mvc;

    @BeforeEach
    void reset() {
        COOKIES.clear();
        refuseWith = 0;
    }

    private static Cookie[] browserCookies() {
        return new Cookie[] {new Cookie(SsoCookie.NAME, OWNER), new Cookie("other-app", "private")};
    }

    @Test
    void addingToCartPassesOnOnlyTheVisitorsLogin() throws Exception {
        mvc.perform(post("/api/cart").cookie(browserCookies()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"product\":\"handcream\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.list").value("Care"));
        assertThat(COOKIES).isNotEmpty();
        assertThat(COOKIES.get(0)).isEqualTo(SsoCookie.NAME + "=" + OWNER);
        assertThat(COOKIES).allSatisfy(c -> assertThat(c).startsWith(SsoCookie.NAME + "=" + OWNER).doesNotContain("other-app"));
    }

    @Test
    void readingCartPassesOnOnlyTheVisitorsLogin() throws Exception {
        mvc.perform(get("/api/cart").cookie(browserCookies())).andExpect(status().isOk());
        assertThat(COOKIES).containsExactly(SsoCookie.NAME + "=" + OWNER);
    }

    @Test
    void aLoginCartRefusesIsSaidPlainly() throws Exception {
        refuseWith = 403;
        mvc.perform(get("/api/cart").cookie(browserCookies())).andExpect(status().isBadGateway());
    }

    private static HttpServer fakeCart() {
        try {
            HttpServer cart = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            cart.createContext("/", x -> {
                COOKIES.add(String.valueOf(x.getRequestHeaders().getFirst("Cookie")));
                x.getRequestBody().readAllBytes();
                if (refuseWith != 0) {
                    answer(x, refuseWith, "{\"error\":\"no access\"}");
                    return;
                }
                String route = x.getRequestMethod() + " " + x.getRequestURI().getPath();
                String lists = "{\"categories\":[{\"id\":7,\"name\":\"Care\"}],\"items\":[]}";
                switch (route) {
                    case "GET /api/csrf" -> {
                        x.getResponseHeaders().add("Set-Cookie", "JSESSIONID=cart-session; Path=/; HttpOnly");
                        answer(x, 200, "{\"headerName\":\"X-XSRF-TOKEN\",\"token\":\"cart-token\"}");
                    }
                    case "GET /api/cart", "POST /api/items" -> answer(x, 200, lists);
                    default -> answer(x, 404, "{}");
                }
            });
            cart.start();
            return cart;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void answer(HttpExchange x, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }
}
