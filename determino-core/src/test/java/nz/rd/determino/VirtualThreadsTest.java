package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.VirtualPinning;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Virtual threads on their carriers: JDK 21's pinning, and JDK 24's lack of it (JEP 491). */
@Tag("reproducer")
class VirtualThreadsTest {
    private static Map<String, Outcome> outcomes(Scenario s, int seeds) {
        Map<String, Outcome> seen = new TreeMap<>();
        for (long seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.5));
            seen.putIfAbsent(o.kind() == Outcome.Kind.FINISHED ? o.label() : o.kind().toString(), o);
        }
        return seen;
    }

    private static Scenario pinning(String method) {
        return Scenario.of(VirtualPinning.class, method).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).processors(2);
    }

    /** The probe: N + 1 virtual threads, N of them blocking inside {@code synchronized}, on N carriers. */
    @Test
    void onJdk21ConsumersBlockedInSynchronizedPinEveryCarrier() {
        Scenario s = pinning("consumersInSynchronized").virtualThreads(0, 21);
        Outcome o = s.run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.label());
        // The daemon threads are named too: the consumers parked (pinned), the producer with no carrier to run on.
        assertTrue(o.detail().contains("producer waits to mount on one of the 2 virtual threads' carriers")
                && o.detail().contains("consumer-0 waits to be unparked"), o.detail());
        Map<String, Outcome> seen = outcomes(s, 100);
        assertTrue(seen.containsKey("DEADLOCK") && Set.of("DEADLOCK", "got 2").containsAll(seen.keySet()), seen.toString());
    }

    /** By default JDK 21's pinning, whatever JDK runs the test: the same run on any host, and the detail says so. */
    @Test
    void byDefaultJdk21PinsWhateverTheHost() {
        Outcome o = pinning("consumersInSynchronized").run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.label());
        assertTrue(o.detail().contains("pinned (JDK 21 rules; set virtualThreads(.., 25))"), o.detail());
        Outcome jdk25 = pinning("consumersInSynchronized").virtualThreads(0, 25).run(Oracle.usual());
        assertEquals("got 2", jdk25.label(), jdk25.kind() + " " + jdk25.detail());
    }

    @Test
    void fromJdk24ABlockedConsumerGivesItsCarrierUp() {
        Map<String, Outcome> seen = outcomes(pinning("consumersInSynchronized").virtualThreads(0, 25), 100);
        assertEquals(Set.of("got 2"), seen.keySet(), seen.toString());
    }

    @Test
    void moreCarriersThanPinnedThreadsLeaveRoomOnJdk21() {
        Map<String, Outcome> seen = outcomes(pinning("consumersInSynchronized").virtualThreads(3, 21), 100);
        assertEquals(Set.of("got 2"), seen.keySet(), seen.toString());
    }

    @Test
    void parkingOutsideAMonitorPinsNothingOnJdk21() {
        Map<String, Outcome> seen = outcomes(pinning("consumersUnpinned").virtualThreads(0, 21), 100);
        assertEquals(Set.of("got 2"), seen.keySet(), seen.toString());
    }

    @Test
    void onJdk21AWaitingThreadsCarrierIsMadeUpFor() {
        Map<String, Outcome> seen = outcomes(pinning("waiters").virtualThreads(0, 21), 100);
        assertEquals(Set.of("woke 2"), seen.keySet(), seen.toString());
    }

    @Test
    void aVirtualThreadSaysItIsOne() {
        Outcome o = pinning("isVirtual").run(Oracle.usual());
        assertEquals("builder=true executor=true platform=false main=false", o.label(), o.kind() + " " + o.detail());
    }

    /** A program whose class loader doesn't see determino (one with no parent) gets the run's threads all the same. */
    @Test
    void theProgramsLoaderNeedNotSeeDetermino() throws Exception {
        ClassLoader alone = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                try (var in = getResourceAsStream(name.replace('.', '/') + ".class")) {
                    if (in == null) {
                        throw new ClassNotFoundException(name);
                    }
                    byte[] bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }

            @Override
            protected java.net.URL findResource(String name) {
                return name.startsWith("examples/")
                        ? VirtualThreadsTest.class.getClassLoader().getResource(name)
                        : null;
            }
        };
        Outcome o = Scenario.of(alone, "examples.Builders", "threads")
                .treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY)
                .run(Oracle.random(1, 0.5));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
    }
}
