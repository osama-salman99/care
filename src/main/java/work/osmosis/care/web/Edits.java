package work.osmosis.care.web;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Changes to the routine, of any kind, checked against {@link Kinds}: a new item, a change to one, or taking one
 * away. A step changes from today onward, so the days before keep the schedule they had; taking a step away ends
 * it yesterday for the same reason.
 */
@Component
public class Edits {

    private final ObjectMapper json = new ObjectMapper();
    private final Routine routine;

    public Edits(Routine routine) {
        this.routine = routine;
    }

    /**
     * {id, field: value …}: changes the item of that id, or adds one when there is no id. Only the fields sent
     * change; an empty value (null, "", [], false) takes the field away. Returns the item's id.
     */
    public String save(String kindId, Map<String, Object> body, LocalDate today) {
        Kinds.Kind kind = kind(kindId);
        for (String key : body.keySet()) {
            if (!key.equals("id") && kind.field(key) == null) {
                throw bad("A " + kind.one() + " has no " + key + ".");
            }
        }
        Object rawId = body.get("id");
        String id = rawId == null || kind.single() ? null : String.valueOf(rawId);
        ObjectNode item;
        JsonNode old;
        if (kind.single()) {
            old = routine.part(kindId);
            item = (ObjectNode) old.deepCopy();
        } else if (id != null) {
            old = find(kind, id, today);
            if (old == null) {
                throw bad("There is no such " + kind.one() + ".");
            }
            item = (ObjectNode) old.deepCopy();
        } else {
            if (kind.fixed()) {
                throw bad(kind.name() + " can be renamed, not added to.");
            }
            old = json.createObjectNode();
            item = json.createObjectNode();
            id = newId(kind, body.get(kind.label()));
            item.put("id", id);
        }
        for (Kinds.Field f : kind.fields()) {
            if (!body.containsKey(f.key())) {
                continue;
            }
            Object v = body.get(f.key());
            if (f.type() == Kinds.Type.DATE && v != null && old.path(f.key()).asString("").equals(String.valueOf(v))) {
                continue;   // unchanged, even if already past
            }
            JsonNode value = empty(v) ? null : check(f, v, today);
            if (f.fromYesterday() && !kind.versioned()) {
                // Past days keep what they had: a date already behind us stays where it is.
                String was = old.path(f.key()).asString("");
                String now = value == null ? "" : value.asString();
                if (!was.isEmpty() && !was.equals(now) && LocalDate.parse(was).isBefore(today.minusDays(1))) {
                    throw bad(f.name() + " is already past, so it stays: past days keep what they had.");
                }
            }
            if (value == null) {
                item.remove(f.key());
            } else {
                item.set(f.key(), value);
            }
        }
        for (Kinds.Field f : kind.fields()) {
            if (f.required() && !item.has(f.key())) {
                throw bad(f.name() + " is needed.");
            }
        }
        if (item.has("from") && item.has("until")
                && item.path("until").asString().compareTo(item.path("from").asString()) < 0) {
            throw bad("The last day can't be before the first.");
        }
        write(kind, id, item, today);
        return id;
    }

    /** Takes an item away; a step ends yesterday instead, so the days it was on keep it. */
    public void remove(String kindId, String id, LocalDate today) {
        Kinds.Kind kind = kind(kindId);
        if (kind.single() || kind.fixed()) {
            throw bad(kind.name() + " can be changed, not taken away.");
        }
        JsonNode old = find(kind, id, today);
        if (old == null) {
            throw bad("There is no such " + kind.one() + ".");
        }
        if (kind.versioned()) {
            ObjectNode item = (ObjectNode) old.deepCopy();
            String yesterday = today.minusDays(1).toString();
            if (!item.has("until") || item.path("until").asString().compareTo(yesterday) > 0) {
                item.put("until", yesterday);
                write(kind, id, item, today);
            }
            return;
        }
        if (old.has("from") && !LocalDate.parse(old.path("from").asString()).isAfter(today)) {
            throw bad("This " + kind.one() + " has begun, so past days fall in it. Give it a last day instead.");
        }
        // Whatever still uses it would be left pointing at nothing. A step that has ended doesn't count.
        for (Kinds.Kind other : Kinds.ALL) {
            for (Kinds.Field f : other.fields()) {
                if (!kindId.equals(f.ref())) {
                    continue;
                }
                for (JsonNode user : routine.items(other.id(), today)) {
                    if (user.path(f.key()).asString("").equals(id) && !Routine.ended(user, today)) {
                        throw bad("Still used by " + label(other, user) + ".");
                    }
                }
            }
        }
        ArrayNode list = json.createArrayNode();
        for (JsonNode x : routine.part(kindId)) {
            if (!x.path("id").asString().equals(id)) {
                list.add(x);
            }
        }
        routine.put(kindId, list);
    }

    private Kinds.Kind kind(String id) {
        Kinds.Kind kind = Kinds.get(id);
        if (kind == null) {
            throw bad("There is no such part of the routine.");
        }
        return kind;
    }

    /** The item as it stands today; a step that only starts later, as it will be. */
    private JsonNode find(Kinds.Kind kind, String id, LocalDate today) {
        if (kind.versioned()) {
            JsonNode now = routine.step(id, today);
            return now != null ? now : routine.step(id, LocalDate.MAX);
        }
        for (JsonNode x : routine.part(kind.id())) {
            if (x.path("id").asString().equals(id)) {
                return x;
            }
        }
        return null;
    }

    private void write(Kinds.Kind kind, String id, ObjectNode item, LocalDate today) {
        if (kind.versioned()) {
            routine.change(id, today, item);
        } else if (kind.single()) {
            routine.put(kind.id(), item);
        } else {
            ArrayNode list = json.createArrayNode();
            boolean found = false;
            for (JsonNode x : routine.part(kind.id())) {
                boolean same = x.path("id").asString().equals(id);
                list.add(same ? item : x);
                found |= same;
            }
            if (!found) {
                list.add(item);
            }
            routine.put(kind.id(), list);
        }
    }

    /** An id made from the name, as "hand-cream", and never one the kind has had. */
    private String newId(Kinds.Kind kind, Object name) {
        String base = name instanceof String s ? s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "") : "";
        if (base.length() > 40) {
            base = base.substring(0, 40).replaceAll("-+$", "");
        }
        if (base.isEmpty()) {
            base = kind.one().replace(' ', '-');
        }
        String id = base;
        for (int n = 2; routine.has(kind.id(), id); n++) {
            id = base + "-" + n;
        }
        return id;
    }

    private static boolean empty(Object v) {
        return v == null || Boolean.FALSE.equals(v) || (v instanceof String s && s.isBlank())
                || (v instanceof List<?> l && l.isEmpty()) || (v instanceof Map<?, ?> m && m.isEmpty());
    }

    private String label(Kinds.Kind kind, JsonNode item) {
        String name = kind.label() == null ? "" : item.path(kind.label()).asString("");
        return "the " + kind.one() + " " + (name.isEmpty() ? item.path("id").asString() : name);
    }

    /** The value as stored, or a refusal saying what is wrong with it. */
    private JsonNode check(Kinds.Field f, Object v, LocalDate today) {
        switch (f.type()) {
            case TEXT, LONG -> {
                if (!(v instanceof String s) || s.strip().length() > f.max()) {
                    throw bad(f.name() + " can be up to " + f.max() + " letters.");
                }
                return json.getNodeFactory().stringNode(s.strip());
            }
            case NUMBER -> {
                if (!(v instanceof Number n) || Double.isNaN(n.doubleValue()) || Math.abs(n.doubleValue()) > f.max()) {
                    throw bad(f.name() + " is a number up to " + f.max() + ".");
                }
                double d = n.doubleValue();
                return d == Math.rint(d) ? json.getNodeFactory().numberNode((long) d) : json.getNodeFactory().numberNode(d);
            }
            case BOOL -> {
                if (!(v instanceof Boolean)) {
                    throw bad(f.name() + " is on or off.");
                }
                return json.getNodeFactory().booleanNode(true);
            }
            case DATE -> {
                return json.getNodeFactory().stringNode(date(f, v, today).toString());
            }
            case DATES -> {
                if (!(v instanceof List<?> list) || list.size() > 60) {
                    throw bad(f.name() + " is a list of up to 60 days.");
                }
                TreeSet<LocalDate> days = new TreeSet<>();
                for (Object d : list) {
                    days.add(date(f, d, today));
                }
                ArrayNode out = json.createArrayNode();
                days.forEach(d -> out.add(d.toString()));
                return out;
            }
            case TIME -> {
                try {
                    LocalTime t = LocalTime.parse(String.valueOf(v));
                    return json.getNodeFactory().stringNode(String.format("%02d:%02d", t.getHour(), t.getMinute()));
                } catch (DateTimeParseException e) {
                    throw bad(f.name() + " is a time, as 07:00.");
                }
            }
            case DAYS -> {
                if (!(v instanceof Map<?, ?> days)) {
                    throw bad(f.name() + " are listed per phase.");
                }
                for (Object phase : days.keySet()) {
                    if (!routine.phases().contains(String.valueOf(phase))) {
                        throw bad("There is no such phase.");
                    }
                }
                ObjectNode out = json.createObjectNode();
                for (String phase : routine.phases()) {
                    Object list = days.get(phase);
                    if (list == null) {
                        list = List.of();
                    }
                    if (!(list instanceof List<?> raw)) {
                        throw bad("The days of a phase are a list.");
                    }
                    TreeSet<Integer> picked = new TreeSet<>();
                    for (Object d : raw) {
                        if (!(d instanceof Integer n) || n < 1 || n > 7) {
                            throw bad("A day runs from 1 (Monday) to 7 (Sunday).");
                        }
                        picked.add(n);
                    }
                    ArrayNode a = out.putArray(phase);
                    picked.forEach(a::add);
                }
                return out;
            }
            case REF -> {
                if (!(v instanceof String s) || !routine.has(f.ref(), s)) {
                    throw bad("There is no such " + Kinds.get(f.ref()).one() + ".");
                }
                return json.getNodeFactory().stringNode(s);
            }
            case CHOICE, COLOUR -> {
                if (!(v instanceof String s) || !f.choices().contains(s)) {
                    throw bad(f.name() + " is one of " + String.join(", ", f.choices()) + ".");
                }
                return json.getNodeFactory().stringNode(s);
            }
            default -> throw new IllegalStateException(f.type().toString());
        }
    }

    private LocalDate date(Kinds.Field f, Object v, LocalDate today) {
        LocalDate d;
        try {
            d = LocalDate.parse(String.valueOf(v));
        } catch (DateTimeParseException e) {
            throw bad(f.name() + " is a date, as 2026-09-28.");
        }
        if (f.fromYesterday() && d.isBefore(today.minusDays(1))) {
            throw bad(f.name() + " can't be before yesterday: past days keep what they had.");
        }
        return d;
    }

    static ResponseStatusException bad(String why) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, why);
    }
}
