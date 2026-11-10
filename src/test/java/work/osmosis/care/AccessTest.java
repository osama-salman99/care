package work.osmosis.care;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.care.help.Reminders;
import work.osmosis.care.web.ApiController;

/**
 * Who gets in: the owner everywhere, a guest of another app nowhere (the "no access" page, never the
 * login), a care:view user reads the routine but changes nothing, and the public files stay public.
 * Each test uses its own guest name, because the wall remembers osmosis-auth's answer for 15 seconds.
 */
@SpringBootTest(properties = {
        "SSO_SIGNING_KEY=" + AccessTest.KEY,
        "spring.datasource.url=jdbc:h2:mem:${random.uuid};DB_CLOSE_DELAY=-1",
        "management.server.port=0",
        // No scheduler, no weather and no Cart during tests: nothing leaves the machine.
        "care.reminders.enabled=false",
        "care.weather.enabled=false",
        "care.cart.url=http://127.0.0.1:1",
        "care.cart.port-file=/nonexistent"
})
@AutoConfigureMockMvc
class AccessTest {

    static final String KEY = "access-test-key";
    static final FakeAuthServer AUTH = FakeAuthServer.start();

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }

    @AfterAll
    static void stop() {
        AUTH.close();
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ApiController api;

    /** The same Monday as ApiTest, so a tick on 14 September is today's. */
    @BeforeEach
    void monday() {
        api.useClock(Clock.fixed(ApiTest.MONDAY.toInstant(), Reminders.HOME));
    }

    static final String[] PUBLIC_FILES = {"/sw.js", "/favicon.svg", "/favicon.png", "/apple-touch-icon.png",
            "/manifest.json", "/icon-192.png", "/icon-512.png", "/icon-maskable-512.png", "/startup-light.png",
            "/startup-dark.png", "/app.css", "/app.js", "/brand.css", "/version"};

    static final String TICK = "{\"date\":\"2026-09-14\",\"step\":\"handcream\",\"done\":%s}";

    private static Cookie owner() {
        return new Cookie(SsoCookie.NAME, TestCookies.v1(KEY, "owner", TestCookies.inAnHour()));
    }

    private static Cookie guest(String user) {
        return new Cookie(SsoCookie.NAME, TestCookies.v2(KEY, user, TestCookies.inAnHour()));
    }

    private static MockHttpServletRequestBuilder page(String path, Cookie c) {
        return get(path).cookie(c).accept(MediaType.TEXT_HTML, MediaType.ALL);
    }

    private static MockHttpServletRequestBuilder api(MockHttpServletRequestBuilder b, Cookie c) {
        return b.cookie(c).accept(MediaType.APPLICATION_JSON);
    }

    private static MockHttpServletRequestBuilder change(MockHttpServletRequestBuilder b, Cookie c, String body) {
        return b.cookie(c).with(csrf()).accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String routine() throws Exception {
        return mvc.perform(api(get("/api/care"), owner())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void theOwnerGetsEverythingWithoutAskingOsmosisAuth() throws Exception {
        mvc.perform(page("/", owner())).andExpect(status().isOk());
        mvc.perform(page("/index.html", owner())).andExpect(status().isOk())
                .andExpect(content().string(containsString("<title>Care</title>")));
        for (String path : new String[] {"/api/care", "/api/csrf", "/api/push/key"}) {
            mvc.perform(api(get(path), owner())).andExpect(status().isOk());
        }
        // Past the wall: Cart is not running during tests, so Care says so instead of refusing.
        mvc.perform(api(get("/api/cart"), owner())).andExpect(status().isBadGateway());
        mvc.perform(change(put("/api/ticks"), owner(), TICK.formatted(true)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ticks", hasSize(1)));
        mvc.perform(change(put("/api/ticks"), owner(), TICK.formatted(false)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ticks", hasSize(0)));
        assertThat(AUTH.hits("owner")).isZero();
    }

    @Test
    void aGuestOfAnotherAppSeesTheNoAccessPageNeverTheLogin() throws Exception {
        AUTH.grant("notes-guest", "notes:edit");
        String html = mvc.perform(page("/", guest("notes-guest")))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("<h1>Care</h1>", "Ask the owner for access.",
                "https://auth.example.test/logout?next=", "Sign out");

        for (MockHttpServletRequestBuilder r : new MockHttpServletRequestBuilder[] {
                api(get("/api/care"), guest("notes-guest")),
                api(get("/api/cart"), guest("notes-guest")),
                api(get("/api/push/key"), guest("notes-guest")),
                api(get("/api/csrf"), guest("notes-guest")),
                api(get("/osmosis/me"), guest("notes-guest")),
                change(put("/api/ticks"), guest("notes-guest"), TICK.formatted(true)),
                change(post("/api/cart"), guest("notes-guest"), "{\"product\":\"handcream\"}")}) {
            mvc.perform(r)
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"no access\"}", JsonCompareMode.STRICT));
        }
        // Their phone still gets the public files the home-screen app loads.
        mvc.perform(get("/sw.js").cookie(guest("notes-guest"))).andExpect(status().isOk());
        mvc.perform(api(get("/api/care"), owner())).andExpect(jsonPath("$.ticks", hasSize(0)));
    }

    @Test
    void aViewerReadsTheRoutineButCannotChangeIt() throws Exception {
        AUTH.grant("viewer", "care:view", "notes:edit");
        String before = routine();

        mvc.perform(page("/", guest("viewer"))).andExpect(status().isOk());
        mvc.perform(api(get("/api/care"), guest("viewer"))).andExpect(status().isOk())
                .andExpect(content().json(before, JsonCompareMode.STRICT));
        mvc.perform(api(get("/api/push/key"), guest("viewer"))).andExpect(status().isOk());
        mvc.perform(api(get("/api/csrf"), guest("viewer"))).andExpect(status().isOk());
        // Past the wall (Cart is not running during tests).
        mvc.perform(api(get("/api/cart"), guest("viewer"))).andExpect(status().isBadGateway());
        mvc.perform(api(get("/osmosis/me"), guest("viewer")))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"user\":\"viewer\",\"owner\":false,\"privileges\":[\"care:view\"]}",
                        JsonCompareMode.STRICT));

        for (MockHttpServletRequestBuilder r : new MockHttpServletRequestBuilder[] {
                change(put("/api/ticks"), guest("viewer"), TICK.formatted(true)),
                change(put("/api/skips"), guest("viewer"), "{\"date\":\"2026-09-14\",\"step\":\"handcream\",\"skipped\":true}"),
                change(put("/api/added"), guest("viewer"), "{\"date\":\"2026-09-14\",\"step\":\"mask\",\"added\":true}"),
                change(put("/api/routine/steps"), guest("viewer"), "{\"id\":\"handcream\",\"title\":\"Sneaky\"}"),
                change(delete("/api/routine/steps/handcream"), guest("viewer"), ""),
                change(put("/api/ratings"), guest("viewer"), "{\"week\":\"2026-09-14\",\"question\":\"x\",\"score\":1}"),
                change(post("/api/cart"), guest("viewer"), "{\"product\":\"handcream\"}"),
                change(put("/api/settings"), guest("viewer"), "{\"checkinReminder\":false}"),
                change(put("/api/push/subscription"), guest("viewer"),
                        "{\"endpoint\":\"https://web.push.apple.com/x\",\"keys\":{\"p256dh\":\"a\",\"auth\":\"b\"}}")}) {
            mvc.perform(r)
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"))
                    .andExpect(content().json("{\"error\":\"forbidden\"}", JsonCompareMode.STRICT));
        }
        assertThat(routine()).isEqualTo(before);
    }

    @Test
    void anEditorCanChangeTheRoutine() throws Exception {
        AUTH.grant("editor", "care:view", "care:edit");
        mvc.perform(change(put("/api/ticks"), guest("editor"), TICK.formatted(true)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ticks", hasSize(1)));
        mvc.perform(change(put("/api/ticks"), guest("editor"), TICK.formatted(false)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ticks", hasSize(0)));
    }

    @Test
    void thePublicFilesAnswerAnyoneAndTheRestStillAsksForTheLogin() throws Exception {
        for (String path : PUBLIC_FILES) {
            mvc.perform(get(path)).andExpect(status().isOk());
        }
        for (String path : new String[] {"/", "/index.html", "/api/care", "/api/cart", "/api/csrf", "/api/push/key",
                "/osmosis/me", "/nothing-here"}) {
            mvc.perform(get(path))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Location", startsWith("https://auth.example.test/?next=")));
        }
    }
}
