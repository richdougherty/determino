package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.run.Choice;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * Two runs on one schedule take the same steps, and each step touches the same things, by the {@code equals} of what it
 * touches: a search compares a step of one run with a step of another, and takes two that touch different things for ones
 * that can't race. So a target must hold nothing of the host's (an address, an identity hash, a thread's id), nor be an
 * object made for each run. Every example runs twice under each model, with memory taken in between so that the second's is
 * elsewhere.
 */
class SameStepsTest {
    private static final Unsafe UNSAFE = unsafe();

    private static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private record Step(String agent, String what, List<Object> touched, List<Boolean> changed) {
        static Step of(Choice.View v) {
            Op op = AgentView.of(v).op();
            List<Object> touched = new ArrayList<>();
            List<Boolean> changed = new ArrayList<>();
            for (int i = 0; i < op.touchCount(); i++) {
                touched.add(op.touchTarget(i));
                changed.add(op.touchChanges(i));
            }
            return new Step(v.id(), op.what(), touched, changed);
        }
    }

    /** The run's steps; null if it lost control. */
    private static List<Step> steps(Method m, MemoryModel model) {
        List<Step> steps = new ArrayList<>();
        Engine.Listener noting = v -> steps.add(Step.of(v));
        Scenario s = Scenario.of(m.getDeclaringClass(), m.getName()).memoryModel(model).stepLimit(1_000).strictStalls();
        Outcome o = Engine.run(s.body(), s.configure(new Config(Oracle.usual())).listening(noting));
        return o.kind() == Outcome.Kind.LOST_CONTROL ? null : steps;
    }

    @Test
    void theStepsOfTwoRunsOnOneScheduleTouchTheSameThings() throws Exception {
        List<String> differ = new ArrayList<>();
        Set<String> lost = new java.util.HashSet<>();
        List<Long> taken = new ArrayList<>();
        Map<String, Method> examples = examples();
        assertTrue(examples.size() > 900, examples.size() + " examples");
        for (Map.Entry<String, Method> e : examples.entrySet()) {
            for (MemoryModel model : MemoryModel.values()) {
                List<Step> first = steps(e.getValue(), model);
                for (int size = 8; size <= 64; size += 8) {
                    taken.add(UNSAFE.allocateMemory(size));
                }
                List<Step> second = steps(e.getValue(), model);
                if (first == null || second == null) {
                    lost.add(e.getKey());
                } else if (!first.equals(second)) {
                    int at = 0;
                    while (at < first.size() && at < second.size() && first.get(at).equals(second.get(at))) {
                        at++;
                    }
                    differ.add(e.getKey() + " under " + model + " at step " + at + ": "
                            + (at < first.size() ? first.get(at) : "none") + " then "
                            + (at < second.size() ? second.get(at) : "none"));
                }
            }
        }
        taken.forEach(UNSAFE::freeMemory);
        assertEquals("", String.join("\n", differ));
        // These lose control in every run, as they are there to; any other may do so by the host's timing alone.
        assertEquals(
                Set.of("examples.HostMonitorStall.realMonitor", "examples.Stalling.realSleepInTheJdk", "examples.env.Outside.hostThread",
                        "examples.env.Outside.hostPool"),
                lost);
    }

    /** Waiting for a carrier had a target made for each run: what one run knew of it said nothing of another. */
    @Test
    @Tag("reproducer")
    void aSearchFindsBothOrdersOfTwoVirtualThreadsOnOneCarrier() {
        assertEquals(
                Set.of("saw 0", "saw 1"),
                Scenario.of(examples.threads.VirtualPinning.class, "oneCarrier").virtualThreads(1, 21).search().run().outcomes().keySet());
    }

    /** The JVM's name of a hidden class has an address in it, another for each run's class, and so had its objects' names. */
    @Test
    @Tag("reproducer")
    void aSearchFindsARaceOnAnObjectOfAHiddenClass() {
        for (String method : new String[] {"hidden", "hiddenSync"}) {
            assertEquals(
                    method.equals("hidden") ? Set.of("1", "2") : Set.of("2"),
                    Scenario.of(examples.generated.Generated.class, method).search().run().outcomes().keySet(),
                    method);
        }
    }

    /** Every public static method without parameters that gives a String, of the examples' public classes. */
    static Map<String, Method> examples() throws Exception {
        Path root = Path.of(java.net.URI.create(
                        examples.HelloWorld.class.getResource("HelloWorld.class").toString()))
                .getParent();
        Map<String, Method> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                String name = "examples." + root.relativize(p).toString().replace(java.io.File.separatorChar, '.');
                name = name.substring(0, name.length() - ".class".length());
                Class<?> c = name.contains("$") ? null : Class.forName(name, false, SameStepsTest.class.getClassLoader());
                if (c == null || !Modifier.isPublic(c.getModifiers())) {
                    continue;
                }
                for (Method m : c.getDeclaredMethods()) {
                    if (Modifier.isPublic(m.getModifiers())
                            && Modifier.isStatic(m.getModifiers())
                            && m.getParameterCount() == 0
                            && m.getReturnType() == String.class) {
                        found.put(name + "." + m.getName(), m);
                    }
                }
            }
        }
        return found;
    }
}
