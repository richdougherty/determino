package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.release.HostIdentity;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * An object printed by identity in a run ({@code Object.toString}, {@code hashCode},
 * {@code System.identityHashCode}): the run's answer, the same in every run of the same schedule, and the same
 * from each of the three. The host JVM picks identity hashes at random, and before the host agent's hook in
 * {@code java.lang.Object} the text of a plain object, a lambda or the run's loader carried the host's while
 * {@code hashCode()} already gave the run's.
 */
class HostIdentityTest {
    private static Scenario typical(Class<?> c) {
        return Scenario.main(c).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
    }

    @Test
    void theSameInTwoRunsAndInAReplay() {
        Outcome a = typical(HostIdentity.Printed.class).run(Oracle.usual());
        Outcome b = typical(HostIdentity.Printed.class).run(Oracle.usual());
        assertEquals(a.label(), b.label());
        assertEquals(a.label(), typical(HostIdentity.Printed.class).replay(a.schedule()).label());
        String label = a.label();
        // Text and number agree: a plain object, the run's loader, and its module.
        agrees(label, "plain java.lang.Object@");
        agrees(label, "Program$Loader@");
        agrees(label, "unnamed module @");
        // The parent loader: a host object, hashed by the run all the same.
        assertTrue(label.contains("PlatformClassLoader@"), label);
    }

    /** The {@code @hex} after {@code marker} is a number the label also prints as {@code hashCode()}'s answer. */
    private static void agrees(String label, String marker) {
        int at = label.indexOf(marker);
        assertTrue(at >= 0, label);
        String hex = label.substring(at + marker.length()).replaceAll("[^0-9a-f].*", "");
        long hash = Long.parseUnsignedLong(hex, 16);
        assertTrue(label.contains(" " + hash + " "), marker + ": " + hash + " in " + label);
    }

    /** Object.toString prints the class's own hashCode where it has one, as on a JVM: only the identity is the run's. */
    @Test
    void aClassWithItsOwnHashCodePrintsIt() {
        assertEquals(
                "own examples.release.HostIdentity$OwnHash@2a",
                typical(HostIdentity.OwnHash.class).run(Oracle.usual()).label());
    }

    @Test
    void aLambdaAndAnArrayAndAnAnonymousClass() {
        Outcome o = typical(HostIdentity.Lambda.class).run(Oracle.usual());
        Outcome again = typical(HostIdentity.Lambda.class).run(Oracle.usual());
        assertEquals(o.label(), again.label());
        String label = o.label();
        assertTrue(label.startsWith("lambda examples.release.HostIdentity$Lambda$$Lambda$1@"), label);
        // The same lambda, hashed by the array's element and by identityHashCode: one answer.
        String hex = label.substring("lambda examples.release.HostIdentity$Lambda$$Lambda$1@".length()).split(" ")[0];
        int hash = Integer.parseUnsignedInt(hex, 16);
        assertTrue(label.contains(" " + hash + " " + hash + " "), label);
        assertTrue(label.contains("array [Ljava.lang.Runnable;@"), label);
        assertTrue(label.contains(" " + hash + " anonymous "), label);
        assertTrue(label.contains("anonymous examples.release.HostIdentity$Lambda$1@"), label);
    }

    /**
     * Spring keeps a map of types: which slot each went to was the JVM's to say, and a run of Spring Session took another
     * number of steps each time.
     */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void hashesMadeOfClassesHashesAreTheSameInEveryRun() {
        String first = hashesOfParts("hashes");
        for (int run = 0; run < 3; run++) {
            assertEquals(first, hashesOfParts("hashes"));
        }
    }

    @Test
    void hashesMadeOfClassesHashesAreTheSumsAProgramCountsOn() throws Exception {
        assertEquals("true true true true", examples.jdk.HashesOfParts.sums());
        assertEquals("true true true true", hashesOfParts("sums"));
        // With java.util stepped inside, Arrays.hashCode is another copy.
        assertEquals(
                "true true true true",
                Scenario.of(examples.jdk.HashesOfParts.class, "sums")
                        .treat(Treatment.UNDER_TEST, "java.util.**")
                        .run(Oracle.usual())
                        .label());
    }

    /** JDK 25's Arrays.hashCode has its loop in another class, where each element's hash was the JVM's. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void hashesMadeOfElementsHashesAreTheSameInEveryRunAndTheirSums() {
        assertEquals("equal", examples.jdk.HashesOfParts.elementsSums());
        for (String inside : new String[] {"java.util.concurrent.**", "java.util.**"}) {
            String first = null;
            for (int run = 0; run < 3; run++) {
                Scenario s = Scenario.of(examples.jdk.HashesOfParts.class, "elements").treat(Treatment.UNDER_TEST, inside);
                String hashes = s.run(Oracle.usual()).label();
                assertEquals(first == null ? hashes : first, hashes);
                first = hashes;
            }
            assertEquals(
                    "equal",
                    Scenario.of(examples.jdk.HashesOfParts.class, "elementsSums")
                            .treat(Treatment.UNDER_TEST, inside)
                            .run(Oracle.usual())
                            .label());
        }
        assertEquals("equal", hashesOfParts("elementsSums"));
    }

    private static String hashesOfParts(String program) {
        return Scenario.of(examples.jdk.HashesOfParts.class, program)
                .run(nz.rd.determino.run.Oracle.usual())
                .label();
    }

    /** A ScopedValue's hash is its own, by its class, but the next of a sequence that the whole JVM shares. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aScopedValuesHashIsTheSameInEveryRun() {
        String first = Scenario.of(examples.jdk.ScopedValues.class, "hashes").run(Oracle.usual()).label();
        assertTrue(first.endsWith("as its text says"), first);
        assertEquals(first, Scenario.of(examples.jdk.ScopedValues.class, "hashes").run(Oracle.usual()).label());
    }
}
