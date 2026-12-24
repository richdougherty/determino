package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;

/** What the library tests share: random runs, outcome sets, a directed fault. */
final class LibRuns {
    private LibRuns() {}

    static Set<String> outcomes(Scenario s, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (o.kind() != Outcome.Kind.PRUNED) { // A discarded run (a promise not kept): not an outcome of the program.
                seen.add(o.label());
            }
        }
        return seen;
    }

    /** The usual run and every random one give {@code expected}. */
    static void assertOnly(String expected, int seeds, Scenario s) {
        assertEquals(expected, s.run(Oracle.usual()).label(), "the usual run");
        assertEquals(Set.of(expected), outcomes(s, seeds));
    }

    /** Some random run gives an outcome {@code wanted} accepts, and replays. */
    static Outcome finds(Scenario s, Predicate<String> wanted, int seeds, String what) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            if (o.kind() == Outcome.Kind.PRUNED) {
                continue; // A discarded run: not an outcome of the program.
            }
            if (wanted.test(o.label())) {
                assertEquals(o.label(), s.replay(o.schedule()).label(), what + ": its schedule replays");
                return o;
            }
            seen.add(o.label());
        }
        return fail(what + " never found in " + seeds + " runs; seen " + seen);
    }

    /**
     * The usual order, and one fault, at the {@code occurrence}th allocation of {@code what} (a class's simple binary
     * name).
     */
    static Oracle faultAt(String what, int occurrence) {
        return new Oracle() {
            int seen;

            @Override
            public int next(Choice.Next c) {
                return 0;
            }

            @Override
            public int resolve(Choice.Resolve c) {
                if (c.what().startsWith("allocation of " + what + " at ") && ++seen == occurrence) {
                    return 1;
                }
                return 0;
            }
        };
    }
}
