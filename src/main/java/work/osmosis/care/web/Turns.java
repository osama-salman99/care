package work.osmosis.care.web;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Steps that take turns, like the shampoos: one wash day uses the one that has waited longest, then rest days
 * follow. Nothing is tied to a weekday, so a wash skipped today moves to tomorrow, and a wash done by hand on any
 * day counts as that one's turn and pushes the next wash back. The days ahead are worked out again from what was
 * really done each time, so they always follow it.
 */
final class Turns {

    /** Days from one wash to the next at the least: one rest day between. */
    static final int MIN_GAP = 2;
    /** Washes in any seven days at the most, so the rest days stretch to two now and then. */
    static final int MAX_IN_WEEK = 3;

    /** What was done, skipped and put on each day by hand, by step id. */
    record History(Map<LocalDate, Set<String>> done, Map<LocalDate, Set<String>> skipped,
                   Map<LocalDate, Set<String>> added) {}

    private Turns() {}

    /**
     * For one group, the steps used or planned on each day from {@code from} to {@code to} (empty: a rest day), for
     * the days the group runs ({@code members} not empty). History from {@code start} on counts, also the ticks of
     * a step from before it took turns ({@code ever}: every step ever in the group). Days before {@code today} hold
     * only what was done; today and later what was done or put there by hand, else the plan: a wash once the rest
     * days are over, not today if one was skipped today.
     */
    static Map<LocalDate, Set<String>> plan(LocalDate start, LocalDate from, LocalDate to, LocalDate today,
                                           Function<LocalDate, List<String>> members, Set<String> ever, History h) {
        Map<LocalDate, Set<String>> out = new TreeMap<>();
        Map<String, LocalDate> lastUsed = new HashMap<>();
        TreeSet<LocalDate> washes = new TreeSet<>();
        for (LocalDate d = start; !d.isAfter(to); d = d.plusDays(1)) {
            List<String> m = members.apply(d);
            Set<String> wash = new LinkedHashSet<>();
            for (String id : ever) {
                if (h.done().getOrDefault(d, Set.of()).contains(id) || h.added().getOrDefault(d, Set.of()).contains(id)) {
                    wash.add(id);
                }
            }
            if (wash.isEmpty() && !m.isEmpty() && !d.isBefore(today) && !skippedAny(h, d, ever) && restOver(d, washes)) {
                String next = null;
                for (String id : m) {
                    if (next == null || lastUsed.getOrDefault(id, LocalDate.MIN).isBefore(lastUsed.getOrDefault(next, LocalDate.MIN))) {
                        next = id;
                    }
                }
                wash.add(next);
            }
            if (!wash.isEmpty()) {
                washes.add(d);
                for (String id : wash) {
                    lastUsed.put(id, d);
                }
            }
            if (!d.isBefore(from) && !m.isEmpty()) {
                out.put(d, wash);
            }
        }
        return out;
    }

    private static boolean skippedAny(History h, LocalDate d, Set<String> ever) {
        for (String id : h.skipped().getOrDefault(d, Set.of())) {
            if (ever.contains(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean restOver(LocalDate d, TreeSet<LocalDate> washes) {
        LocalDate last = washes.isEmpty() ? null : washes.last();
        if (last != null && last.plusDays(MIN_GAP).isAfter(d)) {
            return false;
        }
        return washes.subSet(d.minusDays(6), true, d, false).size() < MAX_IN_WEEK;
    }
}
