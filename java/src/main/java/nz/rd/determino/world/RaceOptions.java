package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.List;

/**
 * What {@link World#detectRaces(RaceOptions)} looks for: every data race, unless told otherwise.
 *
 * <pre>{@code
 * world.detectRaces(new RaceOptions().packages("org.example").exclusiveCalls("org.example.Ring.poll"));
 * }</pre>
 */
public final class RaceOptions {
    private final List<String> words = new ArrayList<>();

    /** Only accesses by the methods of these packages or classes, and accesses to their objects, as {@link World#detectRaces(String...)}. */
    public RaceOptions packages(String... packages) {
        return each("package ", packages);
    }

    /** Also the pairs of accesses that only the order of a lock kept apart: {@link World#potentialRaces}. It takes more memory. */
    public RaceOptions includePotential() {
        words.add("through locks");
        return this;
    }

    /**
     * Methods that only one thread at a time may call on an object, such as the {@code poll} of a queue for one consumer. Two such calls
     * on one object, from two threads, that nothing orders are listed as a race whose accesses have {@link Race.Op#CALL}, even if
     * every field is volatile. The methods of one call of {@code exclusiveCalls} also exclude each other; call it once for each
     * method that excludes only itself.
     *
     * @param methods each as {@code org.example.Ring.poll}, or {@code org.example.Ring} for all methods of the class
     */
    public RaceOptions exclusiveCalls(String... methods) {
        each("call ", methods);
        words.add("exclusive");
        return this;
    }

    private RaceOptions each(String what, String... names) {
        for (String name : names) {
            words.add(what + name);
        }
        return this;
    }

    Object[] words() {
        return words.toArray();
    }
}
