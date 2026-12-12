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
import work.osmosis.care.domain.Added;
import work.osmosis.care.domain.AddedRepository;
import work.osmosis.care.domain.RoutinePart;
import work.osmosis.care.domain.RoutinePartRepository;
import work.osmosis.care.domain.StepVersion;
import work.osmosis.care.domain.Skip;
import work.osmosis.care.domain.SkipRepository;
import work.osmosis.care.domain.StepVersionRepository;
import work.osmosis.care.domain.Tick;
import work.osmosis.care.domain.TickRepository;

/**
 * The routine, all of it in the database: one row per kind of item (products, phases, times of day …, see
 * {@link Kinds}), and the steps as versions, each valid from a day onward, so a change made on the page leaves the
 * days before with the schedule they had. {@code routine.json} only fills an empty database: its steps go in only
 * while there are none, and a kind (products, phases …) only while the database has none of that kind. The server works out from the same rows which steps fall on which day, so the
 * page and the reminders agree.
 */
@Component
public class Routine {

    /** How long one copy trusts its last read; a change made on this copy is seen at once. */
    private static final long FRESH_MS = 10_000;

    private final ObjectMapper json = new ObjectMapper();
    private final JsonNode seed;
    private final StepVersionRepository versions;
    private final RoutinePartRepository parts;
    private final TickRepository ticks;
    private final SkipRepository skips;
    private final AddedRepository added;

    /** How far back what was done counts for steps that take turns: which one waited longest, when the last wash was. */
    static final int TURNS_BACK = 60;

    /** As last read: each kind's items, and each step's versions, oldest first, in the routine's order. */
    private volatile Snapshot read;
    private volatile long readAt;

    record Version(LocalDate from, JsonNode step) {}

    private record Snapshot(Map<String, JsonNode> parts, Map<String, List<Version>> steps) {}

    @Autowired
    public Routine(StepVersionRepository versions, RoutinePartRepository parts, TickRepository ticks,
                   SkipRepository skips, AddedRepository added) throws IOException {
        this(versions, parts, ticks, skips, added, "/routine.json");
    }

    Routine(StepVersionRepository versions, RoutinePartRepository parts, TickRepository ticks, SkipRepository skips,
            AddedRepository added, String resource) throws IOException {
        this.versions = versions;
        this.parts = parts;
        this.ticks = ticks;
        this.skips = skips;
        this.added = added;
        try (InputStream in = Routine.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " is missing from the build");
            }
            seed = json.readTree(in);
        }
        for (Kinds.Kind k : Kinds.ALL) {
            if (k.single()) {
                continue;
            }
            Set<String> ids = new LinkedHashSet<>();
            for (JsonNode item : seed.path(k.id())) {
                String id = item.path("id").asString();
                if (id.isEmpty() || !ids.add(id)) {
                    throw new IllegalStateException("routine.json: every item of " + k.id() + " needs its own id (" + id + ")");
                }
            }
        }
        seed();
    }

    /**
     * Puts in each kind of the file the database has none of, and, into a database without a single step, the file's
     * steps, valid from the day the routine began. A routine already in use never gets the file's steps: they are
     * only a starting point. Run at start-up; two copies starting together may race, and the loser finds it already there.
     */
    public void seed() {
        for (Kinds.Kind k : Kinds.ALL) {
            if (!k.versioned() && !parts.existsById(k.id()) && seed.has(k.id())) {
                try {
                    parts.saveAndFlush(new RoutinePart(k.id(), json.writeValueAsString(seed.path(k.id()))));
                } catch (DataIntegrityViolationException raced) {
                    // The other copy put it in first.
                }
            }
        }
        Set<String> known = new LinkedHashSet<>();
        for (StepVersion v : versions.findAllByOrderByIdAsc()) {
            known.add(v.getStepId());
        }
        LocalDate began = null;
        for (JsonNode p : seed.path("phases")) {
            LocalDate from = LocalDate.parse(p.path("from").asString());
            began = began == null || from.isBefore(began) ? from : began;
        }
        for (JsonNode s : known.isEmpty() ? seed.path("steps") : json.createArrayNode()) {
            try {
                versions.saveAndFlush(new StepVersion(s.path("id").asString(), began, json.writeValueAsString(s)));
            } catch (DataIntegrityViolationException raced) {
                // The other copy put it in first.
            }
        }
        readAt = 0;
    }

    private Snapshot read() {
        Snapshot s = read;
        if (s == null || System.currentTimeMillis() - readAt > FRESH_MS) {
            Map<String, JsonNode> p = new LinkedHashMap<>();
            for (RoutinePart part : parts.findAll()) {
                p.put(part.getName(), json.readTree(part.getBody()));
            }
            Map<String, List<Version>> steps = new LinkedHashMap<>();
            for (StepVersion v : versions.findAllByOrderByIdAsc()) {
                steps.computeIfAbsent(v.getStepId(), k -> new ArrayList<>())
                        .add(new Version(v.getValidFrom(), json.readTree(v.getBody())));
            }
            steps.values().forEach(list -> list.sort((a, b) -> a.from().compareTo(b.from())));
            s = new Snapshot(p, steps);
            read = s;
            readAt = System.currentTimeMillis();
        }
        return s;
    }

    /** A kind that is not the steps: its list of items, or its one item. */
    public JsonNode part(String kind) {
        JsonNode p = read().parts().get(kind);
        Kinds.Kind k = Kinds.get(kind);
        return p != null ? p : k != null && k.single() ? json.createObjectNode() : json.createArrayNode();
    }

    /** Replaces a kind's items (or its one item). */
    public void put(String kind, JsonNode body) {
        String text = json.writeValueAsString(body);
        RoutinePart p = parts.findById(kind).orElse(null);
        if (p == null) {
            parts.saveAndFlush(new RoutinePart(kind, text));
        } else {
            p.setBody(text);
            parts.saveAndFlush(p);
        }
        readAt = 0;
    }

    /** A step as it stood on a day, or null if it did not exist yet. */
    public JsonNode step(String id, LocalDate day) {
        JsonNode found = null;
        for (Version v : read().steps().getOrDefault(id, List.of())) {
            if (!v.from().isAfter(day)) {
                found = v.step();
            }
        }
        return found;
    }

    /** Every step as it stands on a day; one that only starts later as it will be. */
    public ArrayNode steps(LocalDate day) {
        ArrayNode list = json.createArrayNode();
        for (Map.Entry<String, List<Version>> e : read().steps().entrySet()) {
            JsonNode s = step(e.getKey(), day);
            list.add(s != null ? s : e.getValue().get(0).step());
        }
        return list;
    }

    /** The items of a kind as they stand on a day (only the steps change by day). */
    public JsonNode items(String kind, LocalDate day) {
        return "steps".equals(kind) ? steps(day) : part(kind);
    }

    /** The routine as the page reads it: every kind by its id, with each step as it stands on that day. */
    public JsonNode plan(LocalDate day) {
        ObjectNode out = json.createObjectNode();
        for (Kinds.Kind k : Kinds.ALL) {
            out.set(k.id(), items(k.id(), day));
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

    /** Whether a kind has an item of that id; a step counts once it has ever existed. */
    public boolean has(String kind, String id) {
        if ("steps".equals(kind)) {
            return read().steps().containsKey(id);
        }
        for (JsonNode item : part(kind)) {
            if (item.path("id").asString().equals(id)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasStep(String id) { return has("steps", id); }

    public JsonNode products() { return part("products"); }

    public Set<String> phases() {
        Set<String> out = new LinkedHashSet<>();
        part("phases").forEach(p -> out.add(p.path("id").asString()));
        return out;
    }

    public boolean hasQuestion(String id) { return has("questions", id); }

    public Set<String> questions() {
        Set<String> out = new LinkedHashSet<>();
        part("questions").forEach(q -> out.add(q.path("id").asString()));
        return out;
    }

    /** Answers run 0 (the first, none) to scale-1 (the last, a lot). */
    public int scale() { return part("answers").size(); }

    /** The weather tip: {cold, windy, say}. */
    public JsonNode weather() { return part("weather"); }

    /** A time of day's name, or the id if it has none. */
    public String momentName(String id) {
        for (JsonNode m : part("moments")) {
            if (m.path("id").asString().equals(id)) {
                return m.path("name").asString(id);
            }
        }
        return id;
    }

    /** The phase a day falls in, or null before the routine began. The last phase that has started wins. */
    public String phase(LocalDate day) {
        String found = null;
        for (JsonNode p : part("phases")) {
            LocalDate from = LocalDate.parse(p.path("from").asString());
            boolean ended = p.has("until") && day.isAfter(LocalDate.parse(p.path("until").asString()));
            if (!day.isBefore(from) && !ended) {
                found = p.path("id").asString();
            }
        }
        return found;
    }

    /** Whether a step, as it stands on a day, has ended by then. */
    static boolean ended(JsonNode s, LocalDate day) {
        return s.has("until") && day.isAfter(LocalDate.parse(s.path("until").asString()));
    }

    /** The steps that fall on a day, in the routine's order, with that day taken as today. */
    public List<String> due(LocalDate day) {
        return due(day, Set.of(), day);
    }

    /** The same, with the steps put on that day by hand among them, still in the routine's order. */
    public List<String> due(LocalDate day, Set<String> extra, LocalDate today) {
        return due(day, day, today, Map.of(day, extra)).getOrDefault(day, List.of());
    }

    /**
     * The steps that fall on each day from one day to another, the days before the routine began left out. Steps
     * that take turns (see {@link Turns}) follow what was done up to today; the others fall on their weekdays or dates.
     */
    public Map<LocalDate, List<String>> due(LocalDate from, LocalDate to, LocalDate today, Map<LocalDate, Set<String>> extraOn) {
        TurnPlans plans = turnPlans(from, to, today);
        Map<LocalDate, List<String>> out = new LinkedHashMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (phase(d) != null) {
                out.put(d, dueOn(d, extraOn.getOrDefault(d, Set.of()), plans));
            }
        }
        return out;
    }

    /** The group a step takes turns in, is done on the wash days of, or on the rest days of; "" for none. */
    private static String group(JsonNode s) {
        for (String f : List.of("turns", "withTurns", "betweenTurns")) {
            if (!s.path(f).asString("").isBlank()) {
                return s.path(f).asString().trim();
            }
        }
        return "";
    }

    /**
     * Each group's plan by day, and the steps ticked or skipped on each day: a step of a group stays listed on a day
     * it was ticked or skipped, so a skipped wash still shows as skipped (and can be put back) while it moves on.
     */
    private record TurnPlans(Map<String, Map<LocalDate, Set<String>>> byGroup, Map<LocalDate, Set<String>> marked) {}

    private TurnPlans turnPlans(LocalDate from, LocalDate to, LocalDate today) {
        Map<String, Set<String>> ever = new LinkedHashMap<>();
        for (Map.Entry<String, List<Version>> e : read().steps().entrySet()) {
            for (Version v : e.getValue()) {
                String g = v.step().path("turns").asString("").trim();
                if (!g.isEmpty()) {
                    ever.computeIfAbsent(g, k -> new LinkedHashSet<>()).add(e.getKey());
                }
            }
        }
        Map<String, Map<LocalDate, Set<String>>> plans = new LinkedHashMap<>();
        if (ever.isEmpty()) {
            return new TurnPlans(plans, Map.of());
        }
        LocalDate start = from.minusDays(TURNS_BACK);
        Map<LocalDate, Set<String>> done = new LinkedHashMap<>(), skipped = new LinkedHashMap<>(), put = new LinkedHashMap<>();
        for (Tick t : ticks.findByDoneOnGreaterThanEqualOrderByDoneOnAscTickedAtAsc(start)) {
            done.computeIfAbsent(t.getDoneOn(), k -> new LinkedHashSet<>()).add(t.getStepId());
        }
        for (Skip k : skips.findBySkippedOnGreaterThanEqual(start)) {
            skipped.computeIfAbsent(k.getSkippedOn(), x -> new LinkedHashSet<>()).add(k.getStepId());
        }
        for (Added a : added.findByAddedOnGreaterThanEqual(start)) {
            put.computeIfAbsent(a.getAddedOn(), x -> new LinkedHashSet<>()).add(a.getStepId());
        }
        Turns.History history = new Turns.History(done, skipped, put);
        for (Map.Entry<String, Set<String>> g : ever.entrySet()) {
            plans.put(g.getKey(), Turns.plan(start, from, to, today, d -> members(g.getKey(), d), g.getValue(), history));
        }
        Map<LocalDate, Set<String>> marked = new LinkedHashMap<>();
        for (Map<LocalDate, Set<String>> m : List.of(done, skipped)) {
            m.forEach((d, ids) -> marked.computeIfAbsent(d, x -> new LinkedHashSet<>()).addAll(ids));
        }
        return new TurnPlans(plans, marked);
    }

    /** The steps taking turns in a group on a day, in the routine's order; none on a day outside the routine. */
    private List<String> members(String group, LocalDate day) {
        List<String> out = new ArrayList<>();
        if (phase(day) == null) {
            return out;
        }
        for (String id : read().steps().keySet()) {
            JsonNode s = step(id, day);
            if (s != null && !ended(s, day) && group.equals(s.path("turns").asString("").trim())) {
                out.add(id);
            }
        }
        return out;
    }

    private List<String> dueOn(LocalDate day, Set<String> extra, TurnPlans plans) {
        String phase = phase(day);
        List<String> out = new ArrayList<>();
        if (phase == null) {
            return out;
        }
        int weekday = day.getDayOfWeek().getValue();
        for (String id : read().steps().keySet()) {
            JsonNode s = step(id, day);
            if (s == null || ended(s, day)) {
                continue;
            }
            boolean on = false;
            Set<String> wash = plans.byGroup().getOrDefault(group(s), Map.of()).get(day);
            if (wash != null && plans.marked().getOrDefault(day, Set.of()).contains(id)) {
                on = true;
            } else if (wash != null && s.has("turns")) {
                on = wash.contains(id);
            } else if (wash != null && s.has("withTurns")) {
                on = !wash.isEmpty();
            } else if (wash != null && s.has("betweenTurns")) {
                on = wash.isEmpty();
            } else if (s.path("on").size() > 0) {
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
