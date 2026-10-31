package work.osmosis.care;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import eu.osmosis.auth.core.SsoCookie;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import work.osmosis.care.help.Ntfy;
import work.osmosis.care.help.Reminders;
import work.osmosis.care.help.WebPush;
import work.osmosis.care.web.ApiController;
import work.osmosis.care.web.Routine;

@SpringBootTest(properties = {
        "SSO_SIGNING_KEY=test-signing-key",
        "spring.datasource.url=jdbc:h2:mem:${random.uuid};DB_CLOSE_DELAY=-1",
        "management.server.port=0",
        // No scheduler, no weather and no Cart during tests: nothing leaves the machine.
        "care.reminders.enabled=false",
        "care.weather.enabled=false",
        "care.cart.url=http://127.0.0.1:1",
        "care.cart.port-file=/nonexistent"
})
@AutoConfigureMockMvc
class ApiTest {

    /** Monday of week 2 of the treatment phase, mid-morning in Amsterdam. */
    static final ZonedDateTime MONDAY = ZonedDateTime.of(2026, 9, 14, 10, 0, 0, 0, Reminders.HOME);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ApiController api;

    @Autowired
    Routine routine;

    @Autowired
    Reminders reminders;

    @MockitoBean
    Ntfy ntfy;

    // Real keys and storage, but nothing is posted to a push service during tests.
    @MockitoSpyBean
    WebPush push;

    /** Every test starts on an empty database, on the Monday above. */
    @BeforeEach
    void freshDatabase() {
        for (String table : jdbc.queryForList("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES"
                + " WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE'", String.class)) {
            jdbc.execute("TRUNCATE TABLE \"" + table + "\" RESTART IDENTITY");
        }
        routine.seed();
        api.useClock(Clock.fixed(MONDAY.toInstant(), Reminders.HOME));
        when(ntfy.send(anyString(), anyString(), anyString())).thenReturn(true);
        clearInvocations(push);
        doReturn(true).when(push).sendTo(any(), anyString(), anyString(), anyString(), anyString());
    }

    private static final Cookie SIGNED_IN = new Cookie(SsoCookie.NAME,
            SsoCookie.mint("test-signing-key", "owner", System.currentTimeMillis() / 1000 + 3600));

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String body) {
        return b.cookie(SIGNED_IN).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void theRoutineIsBehindTheLogin() throws Exception {
        mvc.perform(get("/api/care"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith("https://auth.example.test/")));
    }

    @Test
    void eachDayGetsItsOwnSteps() {
        // Getting started: scalp scrub Monday and Thursday, hair mask Tuesday, never both on one day.
        // Night cream Wednesday, Saturday and Sunday in both phases.
        assertThat(routine.due(LocalDate.of(2026, 9, 14))).contains("scrub", "conditioner").doesNotContain("mask", "nightcream");
        assertThat(routine.due(LocalDate.of(2026, 9, 15))).contains("mask").doesNotContain("scrub");
        assertThat(routine.due(LocalDate.of(2026, 9, 16))).contains("nightcream").doesNotContain("scrub", "mask");
        assertThat(routine.due(LocalDate.of(2026, 9, 20))).contains("nightcream");
        // Keeping it up starts by itself on 5 October, with the four-week check that day only.
        assertThat(routine.phase(LocalDate.of(2026, 10, 4))).isEqualTo("treatment");
        assertThat(routine.phase(LocalDate.of(2026, 10, 5))).isEqualTo("maintenance");
        assertThat(routine.due(LocalDate.of(2026, 10, 5))).contains("scrub", "fourweeks").doesNotContain("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 10, 10))).contains("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 10, 8))).doesNotContain("scrub", "nightcream", "fourweeks");
        assertThat(routine.due(LocalDate.of(2026, 10, 26))).doesNotContain("fourweeks");
        assertThat(routine.phase(LocalDate.of(2026, 9, 6))).isNull();
    }

    @Test
    void aStepChangesFromTodayOnwardAndPastDaysKeepTheirSchedule() throws Exception {
        // Night cream moves from Wednesday, Saturday and Sunday to Monday only, on Monday 14 September.
        mvc.perform(json(put("/api/steps"), "{\"step\":\"nightcream\",\"title\":\" Renamed step \",\"moment\":\"bed\","
                        + "\"minutes\":\"\",\"how\":\"Dry skin.\",\"days\":{\"treatment\":[1,1],\"maintenance\":[1]}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routine.steps[?(@.id == 'nightcream')].title").value(contains("Renamed step")))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-14')].due[*]", hasItem("nightcream")))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-16')].due[*]", not(hasItem("nightcream"))));
        // The Saturday before still had it; the Monday before still did not.
        assertThat(routine.due(LocalDate.of(2026, 9, 12))).contains("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 9, 7))).doesNotContain("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 10, 5))).contains("nightcream");
        // A second change the same day replaces the first rather than stacking up.
        mvc.perform(json(put("/api/steps"), "{\"step\":\"nightcream\",\"title\":\"Night cream\",\"moment\":\"bed\","
                        + "\"days\":{\"treatment\":[3],\"maintenance\":[3]}}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM step_version WHERE step_id = 'nightcream'", Integer.class)).isEqualTo(2);
        assertThat(routine.due(LocalDate.of(2026, 9, 14))).doesNotContain("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 9, 16))).contains("nightcream");
    }

    @Test
    void aStepCanEndOnADay() throws Exception {
        mvc.perform(json(put("/api/steps"), "{\"step\":\"lipam\",\"title\":\"Lip balm\",\"moment\":\"morning\","
                        + "\"days\":{\"treatment\":[1,2,3,4,5,6,7],\"maintenance\":[1,2,3,4,5,6,7]},\"until\":\"2026-09-28\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routine.steps[?(@.id == 'lipam')].until").value(contains("2026-09-28")));
        assertThat(routine.due(LocalDate.of(2026, 9, 28))).contains("lipam");
        assertThat(routine.due(LocalDate.of(2026, 9, 30))).doesNotContain("lipam").contains("lippm");
        // Clearing the last day brings it back.
        mvc.perform(json(put("/api/steps"), "{\"step\":\"lipam\",\"title\":\"Lip balm\",\"moment\":\"morning\","
                        + "\"days\":{\"treatment\":[1,2,3,4,5,6,7],\"maintenance\":[1,2,3,4,5,6,7]},\"until\":null}"))
                .andExpect(status().isOk());
        assertThat(routine.due(LocalDate.of(2026, 9, 30))).contains("lipam");
    }

    @Test
    void nonsenseStepChangesAreRefused() throws Exception {
        String days = ",\"days\":{\"treatment\":[1],\"maintenance\":[1]}";
        for (String body : List.of(
                "{\"step\":\"nope\",\"title\":\"X\",\"moment\":\"bed\"" + days + "}",
                "{\"step\":\"nightcream\",\"title\":\" \",\"moment\":\"bed\"" + days + "}",
                "{\"step\":\"nightcream\",\"title\":\"X\",\"moment\":\"noon\"" + days + "}",
                "{\"step\":\"nightcream\",\"title\":\"X\",\"moment\":\"bed\",\"days\":{\"treatment\":[8]}}",
                "{\"step\":\"nightcream\",\"title\":\"X\",\"moment\":\"bed\",\"days\":{\"holiday\":[1]}}",
                "{\"step\":\"nightcream\",\"title\":\"X\",\"moment\":\"bed\"" + days + ",\"until\":\"2026-08-29\"}")) {
            mvc.perform(json(put("/api/steps"), body)).andExpect(status().isBadRequest());
        }
        assertThat(routine.due(LocalDate.of(2026, 9, 16))).contains("nightcream");
    }

    @Test
    void thePageGetsTodayAndItsSteps() throws Exception {
        mvc.perform(get("/api/care").cookie(SIGNED_IN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today").value("2026-09-14"))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-14')].phase").value(contains("treatment")))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-14')].due[*]", hasItem("scrub")))
                .andExpect(jsonPath("$.checkinReminder").value(true))
                .andExpect(jsonPath("$.checkinTime").value("19:00"));
    }

    @Test
    void aStepIsTickedAndUnticked() throws Exception {
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"2026-09-14\",\"step\":\"handcream\",\"done\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticks", hasSize(1)))
                .andExpect(jsonPath("$.ticks[0].step").value("handcream"));
        // Ticking twice keeps one tick.
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"2026-09-14\",\"step\":\"handcream\",\"done\":true}"))
                .andExpect(jsonPath("$.ticks", hasSize(1)));
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"2026-09-14\",\"step\":\"handcream\",\"done\":false}"))
                .andExpect(jsonPath("$.ticks", hasSize(0)));
    }

    @Test
    void aStepIsSkippedUnskippedAndDoneAfterAll() throws Exception {
        String handcream = "{\"date\":\"2026-09-14\",\"step\":\"handcream\"";
        mvc.perform(json(put("/api/ticks"), handcream + ",\"done\":true}"));
        // Skipping a done step takes its tick away; a step is either done or skipped, never both.
        mvc.perform(json(put("/api/skips"), handcream + ",\"skipped\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skips", hasSize(1)))
                .andExpect(jsonPath("$.skips[0].step").value("handcream"))
                .andExpect(jsonPath("$.ticks", hasSize(0)));
        mvc.perform(json(put("/api/skips"), handcream + ",\"skipped\":false}"))
                .andExpect(jsonPath("$.skips", hasSize(0)));
        // Ticking a skipped step means it got done after all.
        mvc.perform(json(put("/api/skips"), handcream + ",\"skipped\":true}"));
        mvc.perform(json(put("/api/ticks"), handcream + ",\"done\":true}"))
                .andExpect(jsonPath("$.skips", hasSize(0)))
                .andExpect(jsonPath("$.ticks", hasSize(1)));
        mvc.perform(json(put("/api/skips"), "{\"date\":\"2026-09-14\",\"step\":\"moisturise-the-cat\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aStepFromAnotherDayIsAddedTickedAndTakenOff() throws Exception {
        String mask = "{\"date\":\"2026-09-14\",\"step\":\"mask\"";
        // Hair mask is a Tuesday step; added to Monday it joins that day's steps, in the routine's order.
        mvc.perform(json(put("/api/added"), mask + ",\"added\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.added", hasSize(1)))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-14')].due[*]", hasItem("mask")))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-16')].due[*]", not(hasItem("mask"))));
        assertThat(routine.due(LocalDate.of(2026, 9, 14))).doesNotContain("mask");
        mvc.perform(json(put("/api/ticks"), mask + ",\"done\":true}"))
                .andExpect(jsonPath("$.ticks", hasSize(1)));
        // Taking it off takes its tick with it.
        mvc.perform(json(put("/api/added"), mask + ",\"added\":false}"))
                .andExpect(jsonPath("$.added", hasSize(0)))
                .andExpect(jsonPath("$.ticks", hasSize(0)))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-14')].due[*]", not(hasItem("mask"))));
        // A step that already falls on the day can't be added again.
        mvc.perform(json(put("/api/added"), "{\"date\":\"2026-09-14\",\"step\":\"scrub\",\"added\":true}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void nonsenseTicksAreRefused() throws Exception {
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"2026-09-14\",\"step\":\"moisturise-the-cat\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"2026-09-20\",\"step\":\"handcream\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"yesterday\",\"step\":\"handcream\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void theWeeklyCheckInIsAnsweredChangedAndCleared() throws Exception {
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"oily\",\"score\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ratings", hasSize(1)))
                .andExpect(jsonPath("$.ratings[0].score").value(2));
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"oily\",\"score\":1}"))
                .andExpect(jsonPath("$.ratings", hasSize(1)))
                .andExpect(jsonPath("$.ratings[0].score").value(1));
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"oily\",\"score\":null}"))
                .andExpect(jsonPath("$.ratings", hasSize(0)));
        // A week is its Monday; answers run 0-3; questions come from the routine.
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-16\",\"question\":\"oily\",\"score\":1}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"oily\",\"score\":4}"))
                .andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"mood\",\"score\":1}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cartBeingDownIsSaidPlainly() throws Exception {
        mvc.perform(json(post("/api/cart"), "{\"product\":\"handcream\"}"))
                .andExpect(status().isBadGateway());
        mvc.perform(json(post("/api/cart"), "{\"product\":\"unicorn-tears\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/cart").cookie(SIGNED_IN)).andExpect(status().isBadGateway());
    }

    @Test
    void checkinReminderCanBeTurnedOff() throws Exception {
        mvc.perform(json(put("/api/settings"), "{\"checkinReminder\":false}"))
                .andExpect(jsonPath("$.checkinReminder").value(false));
        reminders.runAt(MONDAY.plusDays(6).withHour(19).withMinute(1));
        verify(ntfy, never()).send(anyString(), anyString(), anyString());
        mvc.perform(json(put("/api/settings"), "{\"checkinReminder\":true}"))
                .andExpect(jsonPath("$.checkinReminder").value(true));
    }

    @Test
    void checkinReminderTimeCanBeChanged() throws Exception {
        mvc.perform(json(put("/api/settings"), "{\"checkinTime\":\"20:30\"}"))
                .andExpect(jsonPath("$.checkinTime").value("20:30"));
        mvc.perform(json(put("/api/settings"), "{\"checkinTime\":\"teatime\"}"))
                .andExpect(status().isBadRequest());
        reminders.runAt(MONDAY.plusDays(6).withHour(19).withMinute(1));
        verify(ntfy, never()).send(anyString(), anyString(), anyString());
        reminders.runAt(MONDAY.plusDays(6).withHour(20).withMinute(31));
        verify(ntfy).send(anyString(), anyString(), anyString());
    }

    @Test
    void eachReminderIsPushedOnceADay() {
        // A whole Monday and a whole Sunday, minute by minute: the five daily ones each day, the check-in on Sunday.
        for (ZonedDateTime day : List.of(MONDAY, MONDAY.plusDays(6))) {
            for (int minute = 0; minute < 24 * 60; minute++) {
                reminders.runAt(day.withHour(minute / 60).withMinute(minute % 60));
            }
        }
        verify(ntfy, times(11)).send(anyString(), anyString(), anyString());
        verify(ntfy, times(2)).send(eq("Multivitamin"), eq("Morning"), anyString());
        verify(ntfy, times(2)).send(eq("Omega-3"), eq("Morning"), anyString());
        verify(ntfy, times(2)).send(eq("Vitamin"), eq("Morning"), anyString());
        verify(ntfy, times(2)).send(eq("Lip balm"), eq("Morning"), anyString());
        verify(ntfy, times(2)).send(eq("Lip balm"), eq("Before bed"), anyString());
        verify(ntfy).send(eq("Care: how was this week?"), anyString(), anyString());
    }

    @Test
    void aDailyReminderWaitsOnlyForWhatIsStillToDo() throws Exception {
        LocalDate monday = MONDAY.toLocalDate();
        assertThat(reminders.step(monday, "Omega-3", "Morning", "omega3")).isNotNull();
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"2026-09-14\",\"step\":\"omega3\",\"done\":true}"))
                .andExpect(status().isOk());
        mvc.perform(json(put("/api/skips"), "{\"date\":\"2026-09-14\",\"step\":\"vitamin\",\"skipped\":true}"))
                .andExpect(status().isOk());
        assertThat(reminders.step(monday, "Omega-3", "Morning", "omega3")).isNull();
        reminders.runAt(MONDAY.withHour(7).withMinute(1));
        verify(ntfy).send(eq("Multivitamin"), eq("Morning"), anyString());
        verify(ntfy).send(eq("Lip balm"), eq("Morning"), anyString());
        verify(ntfy, never()).send(eq("Omega-3"), eq("Morning"), anyString());
        verify(ntfy, never()).send(eq("Vitamin"), eq("Morning"), anyString());
    }

    @Test
    void theAppIsToldWhichSentRemindersAreStillToDo() throws Exception {
        mvc.perform(get("/api/care").cookie(SIGNED_IN)).andExpect(jsonPath("$.waiting.length()").value(0));
        reminders.runAt(MONDAY.withHour(7).withMinute(1));
        mvc.perform(json(put("/api/ticks"), "{\"date\":\"2026-09-14\",\"step\":\"multivitamin\",\"done\":true}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/care").cookie(SIGNED_IN))
                .andExpect(jsonPath("$.waiting[*].tag").value(org.hamcrest.Matchers.contains("omega3", "vitamin", "lipam")))
                .andExpect(jsonPath("$.waiting[1].steps[0]").value("vitamin"));
    }

    static final String PHONE = "{\"endpoint\":\"https://web.push.apple.com/QGuQyavXutnMsQGRwDnaCo\","
            + "\"keys\":{\"p256dh\":\"BOr1aqyHB1rXHv7xKoaXQ8Ei\",\"auth\":\"sZpXO5Ywkb6pWOkRcVv7vQ\"}}";

    @Test
    void thePhoneSignsUpForNotificationsOnce() throws Exception {
        mvc.perform(put("/api/push/subscription").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(PHONE))
                .andExpect(status().is3xxRedirection());
        String key = JsonPath.read(mvc.perform(get("/api/push/key").cookie(SIGNED_IN)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.key");
        assertThat(key).hasSize(87);
        mvc.perform(get("/api/push/key").cookie(SIGNED_IN)).andExpect(jsonPath("$.key").value(key));

        mvc.perform(json(put("/api/push/subscription"), PHONE.replace("https://web.push.apple.com", "https://127.0.0.1:8280")))
                .andExpect(status().isBadRequest());
        // The first sign-up gets a notification at once; the same phone opening the app again does not.
        mvc.perform(json(put("/api/push/subscription"), PHONE)).andExpect(jsonPath("$.sent").value(true));
        mvc.perform(json(put("/api/push/subscription"), PHONE)).andExpect(jsonPath("$.sent").value(false));
        verify(push, times(1)).sendTo(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void theCheckInGoesToTheAppOnceItHasSignedUp() {
        doReturn(true).when(push).send(anyString(), anyString(), anyString(), anyString());
        reminders.runAt(MONDAY.plusDays(6).withHour(19).withMinute(1));
        verify(push).send(eq("Care: how was this week?"), anyString(), anyString(), eq("checkin"));
        verify(ntfy, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void theSundayCheckInPushStopsOnceAnswered() throws Exception {
        LocalDate sunday = LocalDate.of(2026, 9, 20);
        assertThat(reminders.checkin(sunday)).isNotNull();
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"shine\",\"score\":3}"))
                .andExpect(status().isOk());
        assertThat(reminders.checkin(sunday)).isNull();
        reminders.runAt(MONDAY.plusDays(6).withHour(19).withMinute(0));
        verify(ntfy, never()).send(org.mockito.ArgumentMatchers.contains("week"), anyString(), anyString());
    }

    @Test
    void daysBeforeTheRoutineBeganAreNotSent() throws Exception {
        mvc.perform(get("/api/care").cookie(SIGNED_IN))
                .andExpect(jsonPath("$.days[0].date").value("2026-09-07"));
    }
}
