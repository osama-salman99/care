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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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

    static final FakeAuthServer AUTH = FakeAuthServer.start("test-signing-key");

    @DynamicPropertySource
    static void lookup(DynamicPropertyRegistry registry) {
        registry.add("osmosis.auth.lookup-url", AUTH::url);
    }

    @AfterAll
    static void stop() {
        AUTH.close();
    }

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
        mvc.perform(json(put("/api/routine/steps"), "{\"id\":\"nightcream\",\"title\":\" Renamed step \",\"moment\":\"bed\","
                        + "\"minutes\":\"\",\"how\":\"Dry skin.\",\"days\":{\"treatment\":[1,1],\"maintenance\":[1]}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routine.steps[?(@.id == 'nightcream')].title").value(contains("Renamed step")))
                .andExpect(jsonPath("$.routine.steps[?(@.id == 'nightcream')].product").value(contains("nightcream")))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-14')].due[*]", hasItem("nightcream")))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-16')].due[*]", not(hasItem("nightcream"))));
        // The Saturday before still had it; the Monday before still did not.
        assertThat(routine.due(LocalDate.of(2026, 9, 12))).contains("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 9, 7))).doesNotContain("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 10, 5))).contains("nightcream");
        // A second change the same day replaces the first rather than stacking up.
        mvc.perform(json(put("/api/routine/steps"), "{\"id\":\"nightcream\",\"days\":{\"treatment\":[3],\"maintenance\":[3]}}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM step_version WHERE step_id = 'nightcream'", Integer.class)).isEqualTo(2);
        assertThat(routine.due(LocalDate.of(2026, 9, 14))).doesNotContain("nightcream");
        assertThat(routine.due(LocalDate.of(2026, 9, 16))).contains("nightcream");
        assertThat(routine.step("nightcream", LocalDate.of(2026, 9, 16)).path("title").asString()).isEqualTo("Renamed step");
    }

    @Test
    void aStepCanEndOnADay() throws Exception {
        mvc.perform(json(put("/api/routine/steps"), "{\"id\":\"lipam\",\"until\":\"2026-09-28\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routine.steps[?(@.id == 'lipam')].until").value(contains("2026-09-28")));
        assertThat(routine.due(LocalDate.of(2026, 9, 28))).contains("lipam");
        assertThat(routine.due(LocalDate.of(2026, 9, 30))).doesNotContain("lipam").contains("lippm");
        // Clearing the last day brings it back.
        mvc.perform(json(put("/api/routine/steps"), "{\"id\":\"lipam\",\"until\":null}"))
                .andExpect(status().isOk());
        assertThat(routine.due(LocalDate.of(2026, 9, 30))).contains("lipam");
    }

    @Test
    void nonsenseStepChangesAreRefused() throws Exception {
        for (String body : List.of(
                "{\"id\":\"nope\",\"title\":\"X\"}",
                "{\"id\":\"nightcream\",\"title\":\" \"}",
                "{\"id\":\"nightcream\",\"moment\":\"noon\"}",
                "{\"id\":\"nightcream\",\"days\":{\"treatment\":[8]}}",
                "{\"id\":\"nightcream\",\"days\":{\"holiday\":[1]}}",
                "{\"id\":\"nightcream\",\"until\":\"2026-08-29\"}",
                "{\"id\":\"nightcream\",\"colour\":\"red\"}",
                "{\"id\":\"nightcream\",\"remind\":\"teatime\"}",
                "{\"id\":\"nightcream\",\"product\":\"lotion\"}",
                "{\"title\":\"No time of day\",\"moment\":null,\"area\":\"body\"}")) {
            mvc.perform(json(put("/api/routine/steps"), body)).andExpect(status().isBadRequest());
        }
        mvc.perform(json(put("/api/routine/potions"), "{\"name\":\"X\"}")).andExpect(status().isBadRequest());
        assertThat(routine.due(LocalDate.of(2026, 9, 16))).contains("nightcream");
    }

    @Test
    void aNewStepIsAddedFromTodayAndStoppedWithoutTouchingThePast() throws Exception {
        mvc.perform(json(put("/api/routine/steps"), "{\"title\":\"Sunscreen\",\"moment\":\"morning\",\"area\":\"body\","
                        + "\"days\":{\"treatment\":[1,2,3,4,5,6,7],\"maintenance\":[1,2,3,4,5,6,7]}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-14')].due[*]", hasItem("sunscreen")))
                .andExpect(jsonPath("$.days[?(@.date == '2026-09-13')].due[*]", not(hasItem("sunscreen"))));
        // A second one of the same name gets its own id.
        mvc.perform(json(put("/api/routine/steps"), "{\"title\":\"Sunscreen\",\"moment\":\"day\",\"area\":\"body\"}"))
                .andExpect(jsonPath("$.routine.steps[?(@.id == 'sunscreen-2')].moment").value(contains("day")));
        // Stopping a step ends it yesterday: gone from today, still on the days it was on.
        mvc.perform(delete("/api/routine/steps/scrub").cookie(SIGNED_IN).with(csrf())).andExpect(status().isOk());
        assertThat(routine.due(LocalDate.of(2026, 9, 14))).doesNotContain("scrub");
        assertThat(routine.due(LocalDate.of(2026, 9, 10))).contains("scrub");
    }

    @Test
    void productsAreAddedChangedAndOnlyRemovedOnceNothingUsesThem() throws Exception {
        mvc.perform(json(put("/api/routine/products"), "{\"name\":\"Sun cream SPF 30\",\"area\":\"body\",\"shop\":\"Drugstore\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routine.products[?(@.id == 'sun-cream-spf-30')].shop").value(contains("Drugstore")));
        mvc.perform(json(put("/api/routine/products"), "{\"id\":\"sun-cream-spf-30\",\"have\":true,\"shop\":\"\"}"))
                .andExpect(jsonPath("$.routine.products[?(@.id == 'sun-cream-spf-30')].have").value(contains(true)))
                .andExpect(jsonPath("$.routine.products[?(@.id == 'sun-cream-spf-30')].shop").isEmpty());
        mvc.perform(delete("/api/routine/products/nightcream").cookie(SIGNED_IN).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(status().reason("Still used by the step Night cream."));
        mvc.perform(delete("/api/routine/products/sun-cream-spf-30").cookie(SIGNED_IN).with(csrf()))
                .andExpect(jsonPath("$.routine.products[?(@.id == 'sun-cream-spf-30')]").isEmpty());
        // Once the step using it has stopped, a product can go.
        mvc.perform(delete("/api/routine/steps/nightcream").cookie(SIGNED_IN).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete("/api/routine/products/nightcream").cookie(SIGNED_IN).with(csrf())).andExpect(status().isOk());
    }

    @Test
    void aRoutineInUseNeverGetsTheFilesStepsAgain() throws Exception {
        // A routine of its own: every starter step but one is removed, and a new one is added on the page.
        for (String id : jdbc.queryForList("SELECT DISTINCT step_id FROM step_version WHERE step_id <> 'teeth'", String.class)) {
            jdbc.update("DELETE FROM step_version WHERE step_id = ?", id);
        }
        routine.seed();
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT step_id) FROM step_version", Integer.class)).isEqualTo(1);
        // An empty one does get them.
        jdbc.update("DELETE FROM step_version");
        routine.seed();
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT step_id) FROM step_version", Integer.class)).isGreaterThan(10);
    }

    @Test
    void phasesTimesOfDayAndBodyPartsAreEditedToo() throws Exception {
        // Keeping it up starts three days later: 5 October is now still treatment.
        mvc.perform(json(put("/api/routine/phases"), "{\"id\":\"treatment\",\"until\":\"2026-10-07\"}")).andExpect(status().isOk());
        mvc.perform(json(put("/api/routine/phases"), "{\"id\":\"maintenance\",\"from\":\"2026-10-08\"}")).andExpect(status().isOk());
        assertThat(routine.phase(LocalDate.of(2026, 10, 5))).isEqualTo("treatment");
        // A phase that has begun keeps its first day and can't go: past days fall in it.
        mvc.perform(json(put("/api/routine/phases"), "{\"id\":\"treatment\",\"from\":\"2026-09-09\"}")).andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/routine/phases"), "{\"id\":\"treatment\",\"from\":\"2026-09-07\",\"name\":\"Clearing\"}")).andExpect(status().isOk());
        mvc.perform(delete("/api/routine/phases/treatment").cookie(SIGNED_IN).with(csrf())).andExpect(status().isBadRequest());
        // A time of day in use stays; a new one comes and goes.
        mvc.perform(delete("/api/routine/moments/morning").cookie(SIGNED_IN).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/routine/moments"), "{\"name\":\"At noon\"}"))
                .andExpect(jsonPath("$.routine.moments[5].id").value("at-noon"));
        mvc.perform(delete("/api/routine/moments/at-noon").cookie(SIGNED_IN).with(csrf()))
                .andExpect(jsonPath("$.routine.moments.length()").value(5));
        mvc.perform(json(put("/api/routine/areas"), "{\"id\":\"teeth\",\"colour\":\"rose\"}"))
                .andExpect(jsonPath("$.routine.areas[?(@.id == 'teeth')].colour").value(contains("rose")));
        // The page builds its editor from the kinds.
        mvc.perform(get("/api/care").cookie(SIGNED_IN))
                .andExpect(jsonPath("$.kinds[0].id").value("steps"))
                .andExpect(jsonPath("$.kinds[0].fields[0].key").value("title"));
    }

    @Test
    void checkInAnswersCanBeRenamedButNotAddedOrRemoved() throws Exception {
        mvc.perform(json(put("/api/routine/answers"), "{\"id\":\"some\",\"name\":\"Moderate\"}"))
                .andExpect(jsonPath("$.routine.answers[2].name").value("Moderate"));
        mvc.perform(json(put("/api/routine/answers"), "{\"name\":\"Unbearable\"}")).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/routine/answers/some").cookie(SIGNED_IN).with(csrf())).andExpect(status().isBadRequest());
        assertThat(routine.scale()).isEqualTo(4);
        mvc.perform(json(put("/api/routine/questions"), "{\"name\":\"Red skin\",\"area\":\"body\"}")).andExpect(status().isOk());
        assertThat(routine.questions()).contains("red-skin");
    }

    @Test
    void theWeatherTipIsSetOnThePage() throws Exception {
        mvc.perform(json(put("/api/routine/weather"), "{\"cold\":10,\"say\":\"gloves\"}")).andExpect(status().isOk());
        assertThat(routine.weather().path("cold").asInt()).isEqualTo(10);
        assertThat(routine.weather().path("windy").asInt()).isEqualTo(35);
        assertThat(new work.osmosis.care.help.Weather.Today(MONDAY.toLocalDate(), 8, 12, 5).advice(routine.weather()))
                .isEqualTo(new work.osmosis.care.help.Weather.Advice(true, false, 8, 12, "gloves"));
        mvc.perform(json(put("/api/routine/weather"), "{\"cold\":400}")).andExpect(status().isBadRequest());
        mvc.perform(json(put("/api/routine/weather"), "{\"say\":\"\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void aReminderComesFromTheStepsOwnTime() throws Exception {
        // Night cream is on Wednesdays; with a reminder at 21:00 it is sent then, under its own name.
        mvc.perform(json(put("/api/routine/steps"), "{\"id\":\"nightcream\",\"remind\":\"21:00\"}")).andExpect(status().isOk());
        reminders.runAt(MONDAY.plusDays(2).withHour(21).withMinute(1));
        verify(ntfy).send(eq("Night cream"), eq("At bedtime"), anyString());
        // Taking the time away stops it.
        mvc.perform(json(put("/api/routine/steps"), "{\"id\":\"multivitamin\",\"remind\":null}")).andExpect(status().isOk());
        reminders.runAt(MONDAY.plusDays(2).withHour(7).withMinute(1));
        verify(ntfy, never()).send(eq("Multivitamin"), anyString(), anyString());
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
    void thePageIsToldWhenEachReminderIsDueSoItHoldsItBackUntilThen() throws Exception {
        mvc.perform(get("/api/care").cookie(SIGNED_IN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.daily.multivitamin.at").value("07:00"))
                .andExpect(jsonPath("$.daily.multivitamin.title").value("Multivitamin"));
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
    void aSkippedWashStaysOnTheDaySkippedAndMovesToTomorrow() throws Exception {
        for (String body : List.of("{\"id\":\"scrub\",\"turns\":\"Wash\"}", "{\"id\":\"mask\",\"turns\":\"Wash\"}",
                "{\"id\":\"conditioner\",\"withTurns\":\"Wash\"}", "{\"id\":\"water\",\"betweenTurns\":\"Wash\"}")) {
            mvc.perform(json(put("/api/routine/steps"), body)).andExpect(status().isOk());
        }
        LocalDate monday = LocalDate.of(2026, 9, 14), tuesday = monday.plusDays(1);
        assertThat(routine.due(monday)).contains("scrub", "conditioner").doesNotContain("mask", "water");
        mvc.perform(json(put("/api/skips"), "{\"date\":\"2026-09-14\",\"step\":\"scrub\"}")).andExpect(status().isOk());
        // Still listed today, so it shows as skipped and can be put back; no wash today, so water and no conditioner.
        assertThat(routine.due(monday, Set.of(), monday)).contains("scrub", "water").doesNotContain("conditioner", "mask");
        assertThat(routine.due(tuesday, Set.of(), monday)).contains("scrub", "conditioner").doesNotContain("water");
    }

    @Test
    void aStepFromAnotherDayIsAddedTickedAndTakenOff() throws Exception {
        String mask = "{\"date\":\"2026-09-14\",\"step\":\"mask\"";
        // Hair mask is a Tuesday step; added to Monday it joins that day's steps, in the routine's order.
        // Monday is today, so it comes ticked: a step is added to a day because it was done.
        mvc.perform(json(put("/api/added"), mask + ",\"added\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.added", hasSize(1)))
                .andExpect(jsonPath("$.ticks[?(@.date == '2026-09-14')].step", hasItem("mask")))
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
        // Added to a day still to come, it is left to tick.
        mvc.perform(json(put("/api/added"), "{\"date\":\"2026-09-15\",\"step\":\"scrub\",\"added\":true}"))
                .andExpect(jsonPath("$.added", hasSize(1)))
                .andExpect(jsonPath("$.ticks", hasSize(0)));
        // Added to today for later (its moment still to come), it is left to tick too.
        mvc.perform(json(put("/api/added"), "{\"date\":\"2026-09-15\",\"step\":\"scrub\",\"added\":false}"));
        mvc.perform(json(put("/api/added"), mask + ",\"added\":true,\"done\":false}"))
                .andExpect(jsonPath("$.added", hasSize(1)))
                .andExpect(jsonPath("$.ticks", hasSize(0)));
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
        // A whole Monday and a whole Sunday, six to six, minute by minute: the five daily ones each day, the check-in on Sunday.
        for (ZonedDateTime day : List.of(MONDAY, MONDAY.plusDays(6))) {
            for (int minute = 0; minute < 24 * 60; minute++) {
                reminders.runAt(day.withHour(6).withMinute(0).plusMinutes(minute));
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
    void theDayRunsFromSixInTheMorning() throws Exception {
        // Half past one on Tuesday night is still Monday: Today shows Monday, and Monday's steps can be ticked.
        api.useClock(Clock.fixed(MONDAY.plusDays(1).withHour(1).withMinute(30).toInstant(), Reminders.HOME));
        mvc.perform(get("/api/care").cookie(SIGNED_IN)).andExpect(jsonPath("$.today").value("2026-09-14"));
        api.useClock(Clock.fixed(MONDAY.plusDays(1).withHour(6).toInstant(), Reminders.HOME));
        mvc.perform(get("/api/care").cookie(SIGNED_IN)).andExpect(jsonPath("$.today").value("2026-09-15"));
        // Monday's 23:00 reminder, missed while the service was down, still goes out at half past midnight, and only once.
        reminders.runAt(MONDAY.plusDays(1).withHour(0).withMinute(30));
        reminders.runAt(MONDAY.plusDays(1).withHour(0).withMinute(45));
        verify(ntfy, times(1)).send(eq("Lip balm"), eq("Before bed"), anyString());
        // Nothing of Monday's goes out after six, and Tuesday's morning ones wait for seven.
        clearInvocations(ntfy);
        reminders.runAt(MONDAY.plusDays(1).withHour(6).withMinute(30));
        verify(ntfy, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void aDailyReminderWaitsOnlyForWhatIsStillToDo() throws Exception {
        LocalDate monday = MONDAY.toLocalDate();
        // A tap on it opens Today on that step.
        assertThat(reminders.step(monday, "Omega-3", "Morning", "omega3")).containsExactly(
                "Omega-3", "Morning", "https://care.example.test/#do=omega3");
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
    void theSundayCheckInPushStopsOnceEveryQuestionIsAnswered() throws Exception {
        LocalDate sunday = LocalDate.of(2026, 9, 20);
        assertThat(reminders.checkin(sunday)[1]).isEqualTo("5 questions left.");
        String[] questions = {"oily", "dryhair", "dryskin", "dryhands", "shine"};
        for (String q : questions) {
            // One answer missing still leaves the week to do.
            assertThat(reminders.checkin(sunday)).as("before " + q).isNotNull();
            mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"" + q + "\",\"score\":1}"))
                    .andExpect(status().isOk());
        }
        assertThat(reminders.checkin(sunday)).isNull();
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"shine\",\"score\":null}"))
                .andExpect(status().isOk());
        assertThat(reminders.checkin(sunday)[1]).isEqualTo("One question left.");
        mvc.perform(json(put("/api/ratings"), "{\"week\":\"2026-09-14\",\"question\":\"shine\",\"score\":1}"))
                .andExpect(status().isOk());
        reminders.runAt(MONDAY.plusDays(6).withHour(19).withMinute(0));
        verify(ntfy, never()).send(org.mockito.ArgumentMatchers.contains("week"), anyString(), anyString());
    }

    @Test
    void daysBeforeTheRoutineBeganAreNotSent() throws Exception {
        mvc.perform(get("/api/care").cookie(SIGNED_IN))
                .andExpect(jsonPath("$.days[0].date").value("2026-09-07"));
    }
}
