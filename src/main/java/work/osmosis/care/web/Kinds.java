package work.osmosis.care.web;

import java.util.List;

/**
 * What the routine is made of: each kind of item, and the fields one has. The server checks every change against
 * this, and the page builds its editor from it, so a new field is added here and nowhere else.
 */
public final class Kinds {

    private Kinds() {
    }

    public enum Type {
        /** One line of text, up to {@code max} letters. */
        TEXT,
        /** A few lines of text. */
        LONG,
        /** A number between -max and max. */
        NUMBER,
        /** On or off; off is left out. */
        BOOL,
        /** A day. With {@code fromYesterday}, it can't be set or moved before yesterday: past days keep what they had. */
        DATE,
        /** A list of days. */
        DATES,
        /** A time of day, as 07:00. */
        TIME,
        /** For each phase, the weekdays (1 = Monday … 7 = Sunday). */
        DAYS,
        /** The id of an item of another kind, named by {@code ref}. */
        REF,
        /** One of {@code choices}. */
        CHOICE,
        /** One of {@code choices}, each a colour the page knows. */
        COLOUR
    }

    public record Field(String key, String name, Type type, boolean required, int max, String ref,
                        List<String> choices, boolean fromYesterday, String hint) {

        static Field text(String key, String name, int max, boolean required) {
            return new Field(key, name, Type.TEXT, required, max, null, null, false, null);
        }

        static Field of(String key, String name, Type type) {
            return new Field(key, name, type, false, 0, null, null, false, null);
        }

        static Field ref(String key, String name, String kind, boolean required) {
            return new Field(key, name, Type.REF, required, 0, kind, null, false, null);
        }

        Field needed() { return new Field(key, name, type, true, max, ref, choices, fromYesterday, hint); }

        Field upTo(int n) { return new Field(key, name, type, required, n, ref, choices, fromYesterday, hint); }

        Field saying(String text) { return new Field(key, name, type, required, max, ref, choices, fromYesterday, text); }

        Field notBeforeYesterday() { return new Field(key, name, type, required, max, ref, choices, true, hint); }

        Field oneOf(List<String> list) { return new Field(key, name, type, required, max, ref, list, fromYesterday, hint); }
    }

    /**
     * A kind of item. {@code single}: one item, not a list. {@code versioned}: changes count from today onward and
     * the days before keep the old version (the steps). {@code fixed}: items can be renamed but not added or
     * removed, as stored answers count on their number. {@code label}: the field that names an item.
     */
    public record Kind(String id, String name, String one, String label, boolean single, boolean versioned,
                       boolean fixed, List<Field> fields) {

        public Field field(String key) {
            for (Field f : fields) {
                if (f.key().equals(key)) {
                    return f;
                }
            }
            return null;
        }
    }

    public static final List<String> COLOURS = List.of("amber", "violet", "sky", "teal", "lime", "rose", "ice");

    public static final List<Kind> ALL = List.of(
            new Kind("steps", "Steps", "step", "title", false, true, false, List.of(
                    Field.text("title", "Name", 60, true),
                    Field.ref("moment", "When", "moments", true),
                    Field.of("days", "Days", Type.DAYS),
                    Field.of("on", "Only on these days", Type.DATES).saying("In place of the weekdays."),
                    Field.of("until", "Last day", Type.DATE).notBeforeYesterday().saying("Empty: no end."),
                    Field.text("turns", "Takes turns in", 30, false)
                            .saying("Steps with the same name here take turns, in place of the weekdays: one wash, then a rest day or two."),
                    Field.text("withTurns", "On every wash day of", 30, false).saying("Like conditioner after any shampoo."),
                    Field.text("betweenTurns", "On every rest day of", 30, false).saying("Like water between shampoos."),
                    Field.ref("area", "Body part", "areas", true),
                    Field.ref("product", "Product", "products", false),
                    Field.text("minutes", "How long", 20, false),
                    Field.of("how", "How", Type.LONG).upTo(1000),
                    Field.of("optional", "Optional", Type.BOOL).saying("Not counted in the day's total."),
                    Field.of("remind", "Reminder at", Type.TIME).saying("Only while still to do."),
                    Field.text("remindTitle", "Reminder title", 40, false).saying("Empty: the step's name."),
                    Field.text("remindBody", "Reminder text", 60, false).saying("Empty: when in the day it is."),
                    Field.of("progress", "Show the check-in trend", Type.BOOL))),
            new Kind("products", "Products", "product", "name", false, false, false, List.of(
                    Field.text("name", "Name", 80, true),
                    Field.text("detail", "Detail", 80, false).saying("Brand or size, as 150 ml."),
                    Field.ref("area", "Body part", "areas", false),
                    Field.text("use", "Used for", 60, false),
                    Field.text("shop", "Shop", 60, false),
                    Field.of("have", "Have it", Type.BOOL))),
            new Kind("phases", "Phases", "phase", "name", false, false, false, List.of(
                    Field.text("name", "Name", 40, true),
                    Field.of("from", "First day", Type.DATE).needed().notBeforeYesterday(),
                    Field.of("until", "Last day", Type.DATE).notBeforeYesterday().saying("Empty: no end."),
                    Field.of("about", "About", Type.LONG).upTo(300))),
            new Kind("moments", "Times of day", "time of day", "name", false, false, false, List.of(
                    Field.text("name", "Name", 40, true))),
            new Kind("areas", "Body parts", "body part", "name", false, false, false, List.of(
                    Field.text("name", "Name", 40, true),
                    Field.of("colour", "Colour", Type.COLOUR).needed().oneOf(COLOURS))),
            new Kind("questions", "Check-in questions", "question", "name", false, false, false, List.of(
                    Field.text("name", "Name", 40, true),
                    Field.ref("area", "Body part", "areas", false))),
            new Kind("answers", "Check-in answers", "answer", "name", false, false, true, List.of(
                    Field.text("name", "Name", 20, true))),
            new Kind("weather", "Weather tip", "weather tip", null, true, false, false, List.of(
                    Field.of("cold", "Cold at or below (°C)", Type.NUMBER).needed().upTo(40),
                    Field.of("windy", "Windy from (km/h)", Type.NUMBER).needed().upTo(200),
                    Field.text("say", "Tip", 80, true).saying("Shown on cold or windy days."))));

    public static Kind get(String id) {
        for (Kind k : ALL) {
            if (k.id().equals(id)) {
                return k;
            }
        }
        return null;
    }
}
