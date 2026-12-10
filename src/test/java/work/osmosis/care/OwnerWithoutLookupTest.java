package work.osmosis.care;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Clock;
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
import work.osmosis.care.help.Reminders;
import work.osmosis.care.web.ApiController;

/**
 * The owner can never be locked out: with the sign-in service unreachable, the contract's owner cookie still
 * opens everything and still changes the routine. A guest, holding nothing anyone could confirm, is
 * refused without a loop; forged cookies are nobody.
 */
@SpringBootTest(properties = {
        "SSO_SIGNING_KEY=test-signing-key-0123456789",
        "spring.datasource.url=jdbc:h2:mem:${random.uuid};DB_CLOSE_DELAY=-1",
        "management.server.port=0",
        "care.reminders.enabled=false",
        "care.weather.enabled=false",
        "care.cart.url=http://127.0.0.1:1",
        "care.cart.port-file=/nonexistent"
})
@AutoConfigureMockMvc
class OwnerWithoutLookupTest {

    /** The contract's test vectors (key test-signing-key-0123456789, owner owner, exp 4102444800). */
    static final String OWNER_V1 = "b3duZXI6NDEwMjQ0NDgwMDo0N2RlODcxNDA1MmFlN2VmMzgxMWQ1M2YwMWQ1ZmRmMWMyNGE1ZDc0MThjZjBmYmEzYWFjMTMyNjg5NjFjNzNh";
    static final String ALICE_V2 = "YWxpY2U6NDEwMjQ0NDgwMDoyOGY1NWQxMWYwODFlNmIzMGMzM2M1YzUwNDZlMjQ3NmRhNmE2MGQ3MGMyMTY5NjEwNzljYzgwOTU2MTc2NjU1";
    static final String V1_ON_ALICE = "YWxpY2U6NDEwMjQ0NDgwMDo1Zjk1MTU2YTY1YzEzNGZhNTUyMjdiZDk3NzUwMmIxZmM4MjljNTkyNDQ4YjhiNzJkMWM1MGZhMTQ3ODMyMjFm";
    static final String V2_ON_OWNER = "b3duZXI6NDEwMjQ0NDgwMDowNzY0NzgwODRmMjdiM2IzZjE1MmM2YmVmZDM3ZTUwNWE0NWYzMmE5NDdhMGQ2NDFjYjY3Y2ZkMjFhYzhiZDI3";

    @DynamicPropertySource
    static void lookupIsDown(DynamicPropertyRegistry registry) throws IOException {
        int closed;
        try (ServerSocket s = new ServerSocket(0)) {
            closed = s.getLocalPort();
        }
        registry.add("osmosis.auth.lookup-url", () -> "http://127.0.0.1:" + closed + "/api/me");
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ApiController api;

    @BeforeEach
    void monday() {
        api.useClock(Clock.fixed(ApiTest.MONDAY.toInstant(), Reminders.HOME));
    }

    private static Cookie cookie(String value) {
        return new Cookie(SsoCookie.NAME, value);
    }

    @Test
    void theOwnersCookieOpensEverythingWhileOsmosisAuthIsDown() throws Exception {
        Cookie owner = cookie(OWNER_V1);
        mvc.perform(get("/").cookie(owner).accept(MediaType.TEXT_HTML)).andExpect(status().isOk());
        for (String path : new String[] {"/api/care", "/api/csrf", "/api/push/key"}) {
            mvc.perform(get(path).cookie(owner)).andExpect(status().isOk());
        }
        String tick = "{\"date\":\"2026-09-14\",\"step\":\"handcream\",\"done\":%s}";
        mvc.perform(put("/api/ticks").cookie(owner).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(tick.formatted(true)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ticks", hasSize(1)));
        mvc.perform(put("/api/ticks").cookie(owner).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(tick.formatted(false)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ticks", hasSize(0)));
    }

    @Test
    void aGuestIsRefusedWithoutALoopWhenNothingCanBeConfirmed() throws Exception {
        mvc.perform(get("/").cookie(cookie(ALICE_V2)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(content().string(containsString("Ask the owner for access.")));
        mvc.perform(get("/api/care").cookie(cookie(ALICE_V2)).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(content().json("{\"error\":\"no access\"}", JsonCompareMode.STRICT));
    }

    @Test
    void forgedCookiesAreNobody() throws Exception {
        for (String forged : new String[] {V1_ON_ALICE, V2_ON_OWNER}) {
            mvc.perform(get("/api/care").cookie(cookie(forged)))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Location", startsWith("https://auth.example.test/?next=")));
        }
    }
}
