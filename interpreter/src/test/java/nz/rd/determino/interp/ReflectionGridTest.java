package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Test;

/** Reflection, annotations, proxies, class loaders, modules and serialization, each cell against the JVM this test runs on. */
class ReflectionGridTest {
    private static void same(String... parts) {
        List<String> differ = new ArrayList<>();
        for (String part : parts) {
            String[] real;
            try {
                real = ((String) probe.grid.Reflection.run(part)).split("\n");
            } catch (Throwable e) {
                throw new AssertionError(part, e);
            }
            Referee referee = new Referee(Platform.sequential(), PlainTest.SOURCE);
            referee.arguments = List.of(part);
            String[] ours = referee.run("probe.grid.Reflection#run(Ljava/lang/String;)Ljava/lang/Object;", Chooser.FIRST).outcome().split("\n");
            System.out.println(part + ": " + real.length + " lines");
            for (int i = 0; i < Math.max(real.length, ours.length); i++) {
                String r = i < real.length ? real[i] : "(no line)";
                String o = i < ours.length ? ours[i] : "(no line)";
                if (!r.equals(o)) {
                    differ.add(part + " " + i + "\n  real: " + r + "\n  ours: " + o);
                }
            }
        }
        assertEquals("", String.join("\n", differ));
    }

    @Test
    void whatAClassAndItsMembersSay() {
        same("facts", "members", "annotations");
    }

    @Test
    void reflectiveCallsAndFields() {
        same("calls", "fields", "proxies");
    }

    @Test
    void loadersAndModules() {
        same("loaders");
    }

    @Test
    void serialization() {
        same("serialization");
    }

    @Test
    void lookupsAndVarHandles() {
        same("handles");
    }
}
