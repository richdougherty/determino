package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * What the run says when the program reaches something the sandbox doesn't control: at once, by name, and how to
 * bring it in, not seconds later as an engine that has stopped hearing from its threads.
 */
class OutsideControlTest {
    @Test
    void aBlockingJdkClassLeftOutsideIsRefusedWhereItIsReached() {
        long t0 = System.nanoTime();
        Outcome o = JdkGroups.outside(Scenario.of(examples.env.Outside.class, "latch")).run(Oracle.usual());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.toString());
        assertTrue(o.detail().contains("java.util.concurrent.CountDownLatch.<init>") && o.detail().contains("treat(Treatment.UNDER_TEST, \"java.util.concurrent.CountDownLatch\")"),
                o.detail());
        assertTrue(ms < 2_000, ms + " ms");
        // Inside, as it is unless told otherwise, it works.
        assertEquals("done", Scenario.of(examples.env.Outside.class, "latch").run(Oracle.usual()).label());
    }

    @Test
    void guestCodeOnAThreadTheRunDidntStartEndsTheRun() {
        // Once untimed: a first run also loads and rewrites the classes, which a busy machine can take many seconds over.
        Scenario.of(examples.env.Outside.class, "hostThread").run(Oracle.usual());
        long t0 = System.nanoTime();
        Outcome o = Scenario.of(examples.env.Outside.class, "hostThread").run(Oracle.usual());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(Outcome.Kind.LOST_CONTROL, o.kind(), o.toString());
        assertTrue(o.detail().contains("host-thread"), o.detail());
        assertTrue(ms < 3_000, ms + " ms");
    }

    @Test
    void aParallelStreamOfTheJdksIsRefusedWhereItIsMade() {
        // Its work would go to the host's common pool: LOST_CONTROL or FINISHED by the host's timing.
        Outcome o = JdkGroups.outside(Scenario.of(examples.env.Outside.class, "parallel")).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.toString());
        assertTrue(o.detail().contains("java.util.stream.IntStream.parallel") && o.detail().contains("treat(Treatment.UNDER_TEST, \""), o.detail());
    }

    @Test
    void aJdkMonitorAroundGuestCodeIsHarmlessWhileOnlyOneThreadRuns() {
        // Collections.synchronizedList's monitor is real, and never contended: a switch only happens at a hook.
        assertEquals("size=1", Scenario.of(examples.env.Outside.class, "wrapped").run(Oracle.usual()).label());
    }

    @Test
    void jdkCodeThatSynchronisesIsAFenceUnderTheJmm() {
        // Without it, the plain write before the put could be read stale after the get: a bug that isn't there.
        Scenario s = Scenario.of(examples.env.Outside.class, "handoff").memoryModel(MemoryModel.JMM);
        // LibRuns skips PRUNED runs (a promise load buffering made and no thread kept): no outcome of the program.
        assertEquals(java.util.Set.of("x=42"), LibRuns.outcomes(s, 60));
    }

    @Test
    void theJdksOwnNetworkingIsRefusedByName() {
        String[][] cases = {
            {"https", "https URL"}};
        for (String[] c : cases) {
            Outcome o = Scenario.of(examples.net.RealNetwork.class, c[0]).run(Oracle.usual());
            assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), c[0] + ": " + o);
            assertTrue(o.detail().contains(c[1]), c[0] + ": " + o.detail());
        }
    }

    @Test
    void theJdksHttpClientAndAsynchronousChannelsAreInside() {
        // Both were refused by name: java.net.http, and AsynchronousSocketChannel.open (AsyncChannelsTest).
        assertEquals("open true", Scenario.of(examples.net.RealNetwork.class, "async").run(Oracle.usual()).label());
        assertEquals("unknown example.invalid", Scenario.of(examples.net.RealNetwork.class, "http").run(Oracle.usual()).label());
        assertEquals("client true", Scenario.of(examples.net.RealNetwork.class, "httpClient").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    @Test
    void whatIsntTheNetworkStillWorks() {
        // A class file starts 0xCAFEBABE; names get an address, and back, without a resolver.
        assertEquals("ca 1 db1 10.1.2.3 localhost", Scenario.of(examples.net.RealNetwork.class, "local").run(Oracle.usual()).label());
    }
}
