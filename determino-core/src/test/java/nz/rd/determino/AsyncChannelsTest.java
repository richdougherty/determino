package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The JDK's asynchronous channels in a run, over the run's network and disk: the sandbox's own, whose operations wait
 * and complete on threads of the run's, and whose handlers run where their group runs them.
 */
@Tag("reproducer")
class AsyncChannelsTest {
    private static final String ECHO = "ANN HELLO, ANN BYE; BOB HELLO, BOB BYE; accept ended: AsynchronousCloseException";

    @Test
    void anEchoServerWithHandlersAndAClientWithFutures() {
        assertEquals(ECHO, Scenario.of(examples.net.AsyncChannels.class, "echo", "default").run(Oracle.usual()).label());
        assertEquals(ECHO, Scenario.of(examples.net.AsyncChannels.class, "echo", "fixed").run(Oracle.usual()).label());
        // A group on the program's executor, and futures, with java.util.concurrent inside.
        assertEquals(ECHO, Scenario.of(examples.net.AsyncChannels.class, "echo", "executor").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    @Test
    void aServerThatTakesOneWriteForTheWholeReplyIsCaught() {
        // A write completes with what the connection took, perhaps part: the rest of the reply never goes, the client waits.
        Scenario s = Scenario.of(examples.net.AsyncChannels.class, "echo", "naive");
        Outcome bad = null;
        for (int seed = 0; seed < 30 && bad == null; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            bad = o.label().equals(ECHO) ? null : o;
        }
        org.junit.jupiter.api.Assertions.assertNotNull(bad, "never caught");
        assertEquals(Outcome.Kind.DEADLOCK, bad.kind(), bad.toString());
        assertEquals(bad.label(), s.replay(bad.schedule()).label(), "its schedule replays");
    }

    @Test
    void underMeanButValidNetworksAndSchedulesEachRunReplays() {
        // Reads split anywhere, writes that take part, late bytes, spurious selects, handlers on either pool thread.
        Scenario s = Scenario.of(examples.net.AsyncChannels.class, "echo", "fixed").spuriousWakeups()
                .networkLatency(java.time.Duration.ZERO, java.time.Duration.ofMillis(3));
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < 8; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.5));
            seen.add(o.label());
            assertEquals(o.label(), s.replay(o.schedule()).label(), "seed " + seed + " replays");
        }
        assertEquals(Set.of(ECHO), seen);
    }

    @Test
    void aReadTimesOutOnTheRunsClockAndACloseEndsWhatIsPending() {
        assertEquals("InterruptedByTimeoutException after 250 ms, AsynchronousCloseException, ClosedChannelException",
                Scenario.of(examples.net.AsyncChannels.class, "timeouts").run(Oracle.usual()).label());
    }

    @Test
    void whatTheJdksRefuseAtOnceIsRefusedAtOnce() {
        assertEquals("read at once NonReadableChannelException, write at once NonWritableChannelException,"
                        + " lock at once NonWritableChannelException, again at once OverlappingFileLockException,"
                        + " by its channel true null",
                Scenario.of(examples.net.AsyncRefusals.class, "files").run(Oracle.usual()).label());
        assertEquals("unresolved at once UnresolvedAddressException,"
                        + " read after one timed out at once IllegalStateException,"
                        + " after one cancelled at once IllegalStateException, write 1,"
                        + " accept after one cancelled at once RuntimeException",
                Scenario.of(examples.net.AsyncRefusals.class, "sockets").run(Oracle.usual()).label());
    }

    @Test
    void aFileOnTheRunsDisk() {
        assertEquals("11 written, read 11: hello world, size 11", Scenario.of(examples.net.AsyncChannels.class, "file").run(Oracle.usual()).label());
    }

    /**
     * A timeout of {@code Long.MAX_VALUE} days, once the clock has moved, waits: a future's {@code get}, a read's own
     * timeout, a group's {@code awaitTermination}. Their deadline, the clock plus the timeout, wraps; what is left of
     * it, the deadline less the clock, wraps back, as in the JDK's own code.
     */
    @Test
    void theLongestTimeoutsWait() {
        assertEquals(
                "accepted true, read 3, terminated true",
                Scenario.of(examples.net.AsyncLongTimeouts.class, "longTimeouts").run(Oracle.usual()).label());
    }
}
