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
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The routine as written in {@code routine.json}, read once at start-up. The page gets it as it is; the
 * server also works out from it which steps fall on which day, so the page and the server agree.
 */
@Component
public class Routine {

    private final JsonNode plan;
    private final Set<String> steps = new LinkedHashSet<>();
    private final Set<String> questions = new LinkedHashSet<>();
    private final int scale;

    public Routine() throws IOException {
        this("/routine.json");
    }

    Routine(String resource) throws IOException {
        try (InputStream in = Routine.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " is missing from the build");
            }
            plan = new ObjectMapper().readTree(in);
        }
        for (JsonNode s : plan.path("steps")) {
            String id = s.path("id").asString();
            if (id.isEmpty() || !steps.add(id)) {
                throw new IllegalStateException("routine.json: every step needs its own id (" + id + ")");
            }
        }
        for (JsonNode q : plan.path("checkin").path("questions")) {
            questions.add(q.path("id").asString());
        }
        scale = plan.path("checkin").path("scale").size();
    }

    public JsonNode plan() { return plan; }

    public boolean hasStep(String id) { return steps.contains(id); }

    /** A step's title as the page shows it, or its id if it has none. */
    public String title(String id) {
        for (JsonNode s : plan.path("steps")) {
            if (s.path("id").asString().equals(id)) {
                return s.path("title").asString(id);
            }
        }
        return id;
    }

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
        String phase = phase(day);
        List<String> out = new ArrayList<>();
        if (phase == null) {
            return out;
        }
        int weekday = day.getDayOfWeek().getValue();
        for (JsonNode s : plan.path("steps")) {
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
            if (on) {
                out.add(s.path("id").asString());
            }
        }
        return out;
    }
}
