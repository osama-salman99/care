package work.osmosis.care;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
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
import org.springframework.test.web.servlet.MockMvc;
import work.osmosis.care.help.Reminders;
import work.osmosis.care.web.ApiController;

/**
 * Care holds no signing key: the sign-in service vouches for every cookie. The contract's owner cookie it
 * vouches for opens everything and changes the routine. A forged cookie, or one nobody can vouch for while
 * the sign-in service is unavailable, is nobody: the sign-in page, not the "no access" page.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:${random.uuid};DB_CLOSE_DELAY=-1",
        "management.server.port=0",
        "care.reminders.enabled=false",
        "care.weather.enabled=false",
        "care.cart.url=http://127.0.0.1:1",
        "care.cart.port-file=/nonexistent"
})
@AutoConfigureMockMvc
class SignInServiceTest {

    /** The contract's test vectors (key test-signing-key-0123456789, owner owner, exp 4102444800). */
    static final String OWNER_V1 = "b3duZXI6NDEwMjQ0NDgwMDo0N2RlODcxNDA1MmFlN2VmMzgxMWQ1M2YwMWQ1ZmRmMWMyNGE1ZDc0MThjZjBmYmEzYWFjMTMyNjg5NjFjNzNh";
    static final String ALICE_V2 = "YWxpY2U6NDEwMjQ0NDgwMDoyOGY1NWQxMWYwODFlNmIzMGMzM2M1YzUwNDZlMjQ3NmRhNmE2MGQ3MGMyMTY5NjEwNzljYzgwOTU2MTc2NjU1";
    static final String V1_ON_ALICE = "YWxpY2U6NDEwMjQ0NDgwMDo1Zjk1MTU2YTY1YzEzNGZhNTUyMjdiZDk3NzUwMmIxZmM4MjljNTkyNDQ4YjhiNzJkMWM1MGZhMTQ3ODMyMjFm";
    static final String V2_ON_OWNER = "b3duZXI6NDEwMjQ0NDgwMDowNzY0NzgwODRmMjdiM2IzZjE1MmM2YmVmZDM3ZTUwNWE0NWYzMmE5NDdhMGQ2NDFjYjY3Y2ZkMjFhYzhiZDI3";

    static final FakeAuthServer AUTH = FakeAuthServer.start("test-signing-key-0123456789");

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

    @BeforeEach
    void monday() {
        api.useClock(Clock.fixed(ApiTest.MONDAY.toInstant(), Reminders.HOME));
    }

    private static Cookie cookie(String value) {
        return new Cookie(SsoCookie.NAME, value);
    }

    @Test
    void theOwnersCookieOpensEverythingOnceTheSignInServiceVouchesForIt() throws Exception {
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
        assertThat(AUTH.hits("owner")).isPositive();
    }

    @Test
    void aCookieNobodyCanVouchForIsNobodyWhileTheSignInServiceIsUnavailable() throws Exception {
        AUTH.fail("alice", 503);
        mvc.perform(get("/").cookie(cookie(ALICE_V2)).accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith("https://auth.example.test/?next=")))
                .andExpect(content().string(not(containsString("Ask the owner for access."))));
        mvc.perform(get("/api/care").cookie(cookie(ALICE_V2)).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().is3xxRedirection());
        assertThat(AUTH.hits("alice")).isPositive();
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
