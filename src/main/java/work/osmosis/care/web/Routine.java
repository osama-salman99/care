package work.osmosis.care.web;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import work.osmosis.care.domain.StepVersion;
import work.osmosis.care.domain.StepVersionRepository;

/**
 * The routine. Phases, moments, products and the check-in come from {@code routine.json}. The steps live in the
 * database: the file only fills it the first time (and adds a step the database has never had), and after that a
 * step is changed on the page, from a day onward, so the days before keep the schedule they had. The server works
 * out from the same versions which steps fall on which day, so the page and the reminders agree.
 */
@Component
public class Routine {

    /** How long one copy trusts its last read of the steps; a change made on this copy is seen at once. */
    private static final long FRESH_MS = 10_000;

    private final ObjectMapper json = new ObjectMapper();
    private final JsonNode plan;
    private final StepVersionRepository versions;
    private final Set<String> questions = new LinkedHashSet<>();
    private final Set<String> moments = new LinkedHashSet<>();
    private final Set<String> phases = new LinkedHashSet<>();
    private final int scale;
    private final LocalDate began;

    /** Each step's versions, oldest first, in the routine's order, as last read. */
    private volatile Map<String, List<Version>> steps;
    private volatile long readAt;

    record Version(LocalDate from, JsonNode step) {}

    @Autowired
    public Routine(StepVersionRepository versions) throws IOException {
        this(versions, "/routine.json");
    }

    Routine(StepVersionRepository versions, String resource) throws IOException {
        this.versions = versions;
        try (InputStream in = Routine.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " is missing from the build");
            }
            plan = json.readTree(in);
        }
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode s : plan.path("steps")) {
            String id = s.path("id").asString();
            if (id.isEmpty() || !ids.add(id)) {
                throw new IllegalStateException("routine.json: every step needs its own id (" + id + ")");
            }
        }
        for (JsonNode q : plan.path("checkin").path("questions")) {
            questions.add(q.path("id").asString());
        }
        for (JsonNode m : plan.path("moments")) {
            moments.add(m.path("id").asString());
        }
        LocalDate first = null;
        for (JsonNode p : plan.path("phases")) {
            phases.add(p.path("id").asString());
            LocalDate from = LocalDate.parse(p.path("from").asString());
            first = first == null || from.isBefore(first) ? from : first;
        }
        began = first;
        scale = plan.path("checkin").path("scale").size();
        seed();
    }

    /**
     * Puts each step of the file the database has never had in, valid from the day the routine began. Run at
     * start-up; two copies starting together may race, and the loser simply finds the step already there.
     */
    public void seed() {
        Set<String> known = new LinkedHashSet<>();
        for (StepVersion v : versions.findAllByOrderByIdAsc()) {
            known.add(v.getStepId());
        }
        for (JsonNode s : plan.path("steps")) {
            String id = s.path("id").asString();
            if (!known.contains(id)) {
                try {
                    versions.saveAndFlush(new StepVersion(id, began, json.writeValueAsString(s)));
                } catch (DataIntegrityViolationException raced) {
                    // The other copy put it in first.
                }
            }
        }
        readAt = 0;
    }

    private Map<String, List<Version>> steps() {
        if (steps == null || System.currentTimeMillis() - readAt > FRESH_MS) {
            Map<String, List<Version>> out = new LinkedHashMap<>();
            for (StepVersion v : versions.findAllByOrderByIdAsc()) {
                out.computeIfAbsent(v.getStepId(), k -> new ArrayList<>())
                        .add(new Version(v.getValidFrom(), json.readTree(v.getBody())));
            }
            out.values().forEach(list -> list.sort((a, b) -> a.from().compareTo(b.from())));
            steps = out;
            readAt = System.currentTimeMillis();
        }
        return steps;
    }

    /** A step as it stood on a day, or null if it did not exist yet. */
    public JsonNode step(String id, LocalDate day) {
        JsonNode found = null;
        for (Version v : steps().getOrDefault(id, List.of())) {
            if (!v.from().isAfter(day)) {
                found = v.step();
            }
        }
        return found;
    }

    /** The routine as the page reads it, with each step as it stands on that day. */
    public JsonNode plan(LocalDate day) {
        ObjectNode out = ((ObjectNode) plan).deepCopy();
        ArrayNode list = out.putArray("steps");
        for (String id : steps().keySet()) {
            JsonNode s = step(id, day);
            // A step that only starts later is shown as it will be.
            list.add(s != null ? s : steps().get(id).get(0).step());
        }
        return out;
    }

    /**
     * Changes a step from a day onward. A second change the same day replaces the first, so a day has one
     * version of each step.
     */
    public void change(String id, LocalDate from, JsonNode step) {
        String body = json.writeValueAsString(step);
        StepVersion v = versions.findByStepIdAndValidFrom(id, from).orElse(null);
        if (v == null) {
            versions.saveAndFlush(new StepVersion(id, from, body));
        } else {
            v.setBody(body);
            versions.saveAndFlush(v);
        }
        readAt = 0;
    }

    /** The products, as written in the file. */
    public JsonNode products() { return plan.path("products"); }

    public boolean hasStep(String id) { return steps().containsKey(id); }

    public boolean hasMoment(String id) { return moments.contains(id); }

    public Set<String> phases() { return phases; }

    public boolean hasQuestion(String id) { return questions.contains(id); }

    public Set<String> questions() { return questions; }

    /** Answers run 0 (none) to scale-1 (a lot). */
    public int scale() { return scale; }

    /** The phase a day falls in, or null before the routine began. The last phase that has started wins. */
    public String phase(LocalDate day) {
        String found = null;
        for (JsonNode p : plan.path("phases")) {
            LocalDate from = LocalDate.parse(p.path("from").asString());
            boolean ended = p.has("until") && day.isAfter(LocalDate.parse(p.path("until").asString()));
            if (!day.isBefore(from) && !ended) {
                found = p.path("id").asString();
            }
        }
        return found;
    }

    /** The steps that fall on a day, in the routine's order. */
    public List<String> due(LocalDate day) {
        return due(day, Set.of());
    }

    /** The same, with the steps put on that day by hand among them, still in the routine's order. */
    public List<String> due(LocalDate day, Set<String> extra) {
        String phase = phase(day);
        List<String> out = new ArrayList<>();
        if (phase == null) {
            return out;
        }
        int weekday = day.getDayOfWeek().getValue();
        for (String id : steps().keySet()) {
            JsonNode s = step(id, day);
            if (s == null || (s.has("until") && day.isAfter(LocalDate.parse(s.path("until").asString())))) {
                continue;
            }
            boolean on = false;
            if (s.has("on")) {
                for (JsonNode d : s.path("on")) {
                    on |= d.asString().equals(day.toString());
                }
            } else {
                for (JsonNode d : s.path("days").path(phase)) {
                    on |= d.asInt() == weekday;
                }
            }
            if (on || extra.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }
}
