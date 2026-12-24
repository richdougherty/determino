package examples.jdk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** A switch over types, most of them the JDK's. */
public final class PatternSwitch {
    private PatternSwitch() {}

    sealed interface Shape permits Square, Many {}

    record Square(int side) implements Shape {}

    record Many(List<Integer> sides) implements Shape {}

    record Held(Object value, Object unit) {}

    private static String kind(Object o) {
        return switch (o) {
            case null -> "null";
            case ConcurrentHashMap<?, ?> m -> "concurrent map";
            case Map<?, ?> m -> "map";
            case ArrayList<?> l when l.isEmpty() -> "empty array list";
            case List<?> l when l.size() == 1 -> "list of one";
            case List<?> l -> "list";
            case ConcurrentLinkedQueue<?> q -> "queue";
            case Set<?> s -> "set";
            case Many(List<Integer> sides) -> "sides " + sides.size();
            case Shape s -> "shape";
            case Held(List<?> l, TimeUnit u) -> "held list " + l.size();
            case Held(Map<?, ?> m, Object u) -> "held map";
            case Held h -> "held";
            case Optional<?> p -> "optional";
            case TimeUnit u -> "unit";
            case List[] a -> "lists";
            default -> "other";
        };
    }

    private static String unit(TimeUnit u) {
        return switch (u) {
            case DAYS -> "days";
            case TimeUnit t when t == TimeUnit.HOURS -> "hours";
            default -> "shorter";
        };
    }

    private static String constant(Object o) {
        return switch (o) {
            case TimeUnit.DAYS -> "days";
            case TimeUnit u -> "unit";
            case Thread.State.NEW -> "new";
            case Colour.RED -> "red";
            case Set<?> s -> "set";
            default -> "other";
        };
    }

    enum Colour {
        RED,
        BLUE
    }

    public static String kinds() {
        List<String> kinds = new ArrayList<>();
        for (Object o : new Object[] {
            new ConcurrentHashMap<>(),
            new HashMap<>(),
            new ArrayList<>(List.of(1)),
            List.of(1, 2),
            new CopyOnWriteArrayList<>(),
            new ConcurrentLinkedQueue<>(),
            new HashSet<>(),
            new Many(List.of(1, 2, 3)),
            new Square(1),
            Optional.empty(),
            TimeUnit.DAYS,
            new List<?>[0],
            new ArrayList<>(),
            new Held(List.of(1), TimeUnit.DAYS),
            new Held(List.of(1), 1),
            new Held(new HashMap<>(), 1),
            "text",
            null
        }) {
            kinds.add(kind(o));
        }
        for (Object o : new Object[] {
            TimeUnit.DAYS, TimeUnit.HOURS, Thread.State.NEW, Thread.State.BLOCKED, Colour.RED, Colour.BLUE, new HashSet<>()
        }) {
            kinds.add(constant(o));
        }
        return kinds + unit(TimeUnit.DAYS) + unit(TimeUnit.HOURS) + unit(TimeUnit.SECONDS);
    }
}
