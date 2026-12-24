package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A program sees a JDK class under the JDK's name, whether or not the sandbox runs its own copy of it. */
public class ClassNamesTest {
    @Test
    void aCopiedJdkClassHasTheJdksName() {
        Scenario s = Scenario.main(examples.names.NamesItsClasses.class)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64);
        assertEquals(
                "java.util.concurrent.ConcurrentHashMap"
                        + " ConcurrentHashMap java.util.concurrent.ConcurrentHashMap java.util.concurrent.ConcurrentHashMap"
                        + " java.util.concurrent class java.util.concurrent.ConcurrentHashMap"
                        + " java.util.concurrent.atomic.AtomicInteger"
                        + " true"
                        + " examples.names.NamesItsClasses"
                        + " java.util.concurrent.ConcurrentHashMap",
                s.run(Oracle.usual()).label());
    }

    /**
     * A copy's nested class and its arrays go by the JDK's names, and {@code Class.forName} and {@code loadClass} of
     * those names give the run's copies. Pinned gaps (an accepted gap): an array class's own {@code getName} (and so
     * its {@code toString}) still shows the surrogate name, as the JVM makes it from the name the element class was
     * defined under; and the JVM's own messages (a failed cast's) name the class it links, the surrogate. A frame of
     * a copy prints as the JDK's own does: the run's loader is unnamed.
     */
    @Test
    void nestedClassesAndArraysOfACopyHaveTheJdksNames() {
        Scenario s = Scenario.main(examples.names.NamesNestedClasses.class)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64);
        assertEquals(
                "java.util.concurrent.ConcurrentHashMap$KeySetView KeySetView"
                        + " java.util.concurrent.ConcurrentHashMap.KeySetView"
                        + " java.util.concurrent.ConcurrentHashMap java.util.concurrent"
                        + " java.util.concurrent"
                        + " ConcurrentHashMap[] java.util.concurrent.ConcurrentHashMap[]"
                        + " java.util.concurrent.ConcurrentHashMap[]"
                        + " [Ldetermino.surrogate.java.util.concurrent.ConcurrentHashMap;" // Pinned: the JVM's name.
                        + " true true true true true"
                        + " at java.util.concurrent.ConcurrentHashMap.putVal"
                        + " true", // Pinned: the JVM's message names the surrogate.
                s.run(Oracle.usual()).label());
    }

    /**
     * A copy reaches a member of the JDK's own class it can't name from outside its package through a bridge that
     * finds that class by the JDK's name in the run's loader (LinkedList's copy reading AbstractList.modCount, the
     * host's class, when java.util's collections are inside). So the run's loader keeps the JDK's names for the JDK's
     * classes: only the program's own Class.forName, loadClass and Lookup.findClass give a copy for a JDK name. (The
     * JVM would refuse a copy for that name anyway: it checks a loader gives the class it asked for by name.)
     */
    @Test
    void theRunsLoaderGivesTheJdksClassForTheJdksName() {
        Scenario s = Scenario.main(examples.names.NamesBridged.class)
                .treat(Treatment.UNDER_TEST, JdkGroups.RACY_COLLECTIONS)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64);
        assertEquals("[1, 2] java.util.LinkedList true", s.run(Oracle.usual()).label());
    }

    /**
     * A method type keeps its descriptor once made, with the name a copy shows. The constructor of a lambda's class that
     * captures a Map has such a type: if the program had asked for its descriptor before, the lambda didn't link
     * (NoSuchMethodError).
     */
    @Test
    @Tag("reproducer")
    void aLambdaLinksAfterTheProgramAsksForADescriptor() {
        Outcome o = Scenario.main(examples.names.AsksForADescriptor.class).run(Oracle.usual());
        assertEquals("(Ljava/util/Map;)V 1", o.label(), o.toString());
    }

    /**
     * The JDK's {@code LambdaMetafactory} writes each class's name into the lambda class it makes: a lambda naming a
     * copy (its interface, a captured value, a method's parameter) or in a copy is made with the copies showing their
     * surrogate names, or the JVM would link the JDK's classes instead (LinkageRt.metafactory). So is a copy that a
     * method handle is made an instance of (MethodHandleProxies). A copy's package is
     * interned, as the JDK's are, or the lambda class a copy makes isn't in the copy's package (VerifyAccess compares
     * by identity). A proxy's class, which {@code Proxy} writes the same way, is renamed as it is defined
     * (Program.OTHERS_CLASSES).
     */
    @Test
    void lambdasNamingCopiesLink() {
        Scenario s = Scenario.main(examples.names.NamesInLambdas.class)
                .treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64);
        assertEquals(
                "called 1 1 [1, 3] java.util.concurrent.Callable proxied handled true"
                        + " java.util.concurrent.locks.LockSupport java.lang.Thread",
                s.run(Oracle.usual()).label());
    }
}
