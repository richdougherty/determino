package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.TreeSet;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Progress;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Spins;
import nz.rd.determino.run.Stepper;
import nz.rd.determino.run.Thrown;
import org.junit.jupiter.api.Test;

/** What {@code nz.rd.determino.run} shows its user. */
class RunPackageTest {
    private static final List<Class<?>> PUBLIC = List.of(
            Choice.class, Oracle.class, Outcome.class, Progress.class, Reduction.class, Schedule.class, Search.class,
            SearchResult.class, Spins.class, Stepper.class, Thrown.class);

    /** The engine's types may change in any release, so no public signature names one. */
    @Test
    void noPublicSignatureNamesATypeOfTheEnginesOwn() {
        TreeSet<String> found = new TreeSet<>();
        PUBLIC.forEach(c -> internal(c, found));
        assertEquals(List.of(), List.copyOf(found));
    }

    /** A user is given these and makes none, so that they can say more in a later release. */
    @Test
    void whatOnlyARunMakesHasNoPublicConstructor() {
        for (Class<?> c : List.of(Outcome.class, SearchResult.class, Search.class, Stepper.class, Thrown.class)) {
            assertEquals(0, c.getConstructors().length, c.getName());
        }
    }

    /** An oracle of a user's own answers two questions, and isn't asked what only determino's own can say. */
    @Test
    void anOracleIsItsTwoChoices() {
        TreeSet<String> asked = new TreeSet<>();
        for (Method m : Oracle.class.getMethods()) {
            if (!Modifier.isStatic(m.getModifiers())) {
                asked.add(m.getName());
            }
        }
        assertEquals(List.of("next", "resolve"), List.copyOf(asked));
    }

    private static void internal(Class<?> c, TreeSet<String> found) {
        String name = c.getName().replaceAll(".*\\.", "");
        for (Class<?> i : c.getInterfaces()) {
            note(name, " is ", i, found);
        }
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers()) && !m.isSynthetic()) {
                note(name, "." + m.getName() + " ", m.getReturnType(), found);
                for (Class<?> p : m.getParameterTypes()) {
                    note(name, "." + m.getName() + "(", p, found);
                }
            }
        }
        for (Constructor<?> k : c.getConstructors()) {
            for (Class<?> p : k.getParameterTypes()) {
                note(name, "(", p, found);
            }
        }
        for (Class<?> n : c.getDeclaredClasses()) {
            if (Modifier.isPublic(n.getModifiers())) {
                internal(n, found);
            }
        }
    }

    private static void note(String where, String how, Class<?> type, TreeSet<String> found) {
        if (type.getName().startsWith("nz.rd.determino.internal.")) {
            found.add(where + how + type.getSimpleName() + (how.endsWith("(") ? ")" : ""));
        }
    }
}
