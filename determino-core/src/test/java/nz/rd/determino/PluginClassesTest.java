package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Classes that class loaders of the program's own load are in the run as the program's are ({@link examples.Plugins}). */
class PluginClassesTest {
    private static Scenario scenario(String method, MemoryModel m) {
        return Scenario.of(examples.Plugins.class, method).memoryModel(m);
    }

    private static Set<String> outcomes(String method, MemoryModel m) {
        return new TreeSet<>(scenario(method, m).search().bound(2).run().outcomes().keySet());
    }

    /**
     * A plugin's class that uses another's fields gets those of the class the JVM links it to, its own loader's, not the
     * program's class of that name.
     */
    @Test
    @Tag("reproducer")
    void eachLoadersClassesHaveTheirOwnFields() throws Exception {
        String jvm = examples.Plugins.alone();
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals(jvm, scenario("alone", m).run(Oracle.usual()).label(), m.name());
        }
    }

    /** A search steps inside the plugins' classes, whichever loader defined them, under the model it was given. */
    @Test
    @Tag("reproducer")
    void aPluginsThreadsAreSearched() {
        for (String method : new String[] {"bufferedDefined", "bufferedUrls", "bufferedBeside"}) {
            assertEquals(Set.of("0 1", "1 0", "1 1"), outcomes(method, MemoryModel.SEQUENTIAL), method);
            assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes(method, MemoryModel.X86_64), method);
            assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes(method, MemoryModel.ARM64), method);
        }
    }

    /** Another class's field is a volatile if that class says so, and a plugin's lock is a lock. */
    @Test
    @Tag("reproducer")
    void aPluginsVolatilesAndLocksOrder() {
        assertEquals(Set.of("0 0", "0 1", "1 1"), outcomes("published", MemoryModel.ARM64));
        assertEquals(Set.of("2"), outcomes("locked", MemoryModel.ARM64));
    }

    /**
     * Where the JVM asks the program's class loader for a class it holds locks of its own, so nothing switches there
     * (the searches above would lose control); where the program's threads ask it themselves, its races are found.
     */
    @Test
    @Tag("reproducer")
    void theProgramsOwnCallsOfItsLoaderAreSearched() {
        assertEquals(Set.of("1", "2"), outcomes("counted", MemoryModel.SEQUENTIAL));
    }

    /** The program meets no class loader of determino's as a parent. */
    @Test
    @Tag("reproducer")
    void parentsAreTheOnesTheProgramGave() throws Exception {
        assertEquals("true true true true true true", examples.Plugins.parents());
        assertEquals(
                "true true true true true true",
                scenario("parents", MemoryModel.SEQUENTIAL).run(Oracle.usual()).label());
    }
}
