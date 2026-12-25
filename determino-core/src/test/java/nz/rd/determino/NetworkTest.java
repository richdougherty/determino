package nz.rd.determino;

import java.time.Duration;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import examples.net.Echo;
import examples.net.EventLoop;
import examples.net.Framing;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * TCP programs on the sandbox's sockets and NIO, in one process: TCP's ends, resets, half-closes and timeouts; a read
 * isn't a message, frames decode wherever reads end, an NIO event loop never loses a task or a write; and each bug is
 * made to fail, its schedule replaying. Reverse lookups are answered by the run, not the host's resolver.
 */
@Tag("reproducer")
class NetworkTest {
    private static void only(String correct, Class<?> c, String variant) {
        Scenario s = Scenario.of(c, "scenario", variant);
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < 20; seed++) {
            seen.add(s.run(Oracle.random(seed, 0.3)).label());
        }
        assertEquals(Set.of(correct), seen, c.getSimpleName() + " " + variant);
    }

    private static void fails(String correct, Class<?> c, String variant) {
        Scenario s = Scenario.of(c, "scenario", variant);
        Outcome failure = null;
        for (int seed = 0; seed < 100 && failure == null; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            failure = o.label().equals(correct) ? null : o;
        }
        assertNotNull(failure, c.getSimpleName() + " " + variant + " was never made to fail");
        org.junit.jupiter.api.Assertions.assertFalse(failure.label().contains("No enum constant"), failure.label());
        assertEquals(failure.label(), s.replay(failure.schedule()).label(), "its schedule replays");
    }

    private static String once(String method) {
        return Scenario.of(examples.net.Basics.class, method).run(Oracle.usual()).label();
    }

    /** The other end of a closed connection, as on a JVM on Linux, whose answers {@code Resets.main} prints. */
    @ParameterizedTest
    @CsvSource({
        "socket, -1, false, end end",
        "socket, -1, true, end end",
        "socket, 0, false, reset reset",
        "socket, 0, true, reset reset",
        "socket, 1, false, end end",
        "socket, 1, true, end end",
        "channel, -1, false, end end",
        "channel, -1, true, reset reset",
        "channel, 0, false, reset reset",
        "channel, 0, true, reset reset",
        "channel, 1, false, end end",
        "channel, 1, true, reset reset",
        "selected, -1, false, end end",
        "selected, -1, true, end end",
        "selected, 0, false, reset reset",
        "selected, 0, true, reset reset",
        "selected, 1, false, end end",
        "selected, 1, true, end end"
    })
    @Tag("reproducer")
    void theOtherEndSeesHowAConnectionWasClosed(String kind, int linger, boolean unread, String seen) {
        assertEquals(seen, resets("closed", kind, linger, unread));
    }

    private static String resets(String method, Object... args) {
        return Scenario.of(examples.net.Resets.class, method, args).run(Oracle.usual()).label();
    }

    @Test
    void socketsBehaveAsTcpDoes() {
        assertEquals("refused", once("refused"));
        assertEquals("end of stream", once("endOfStream"));
        assertEquals("read 42", once("socketFactory"));
        assertEquals("read -1", once("unreadDataResets"));
        assertEquals("Broken pipe", once("writeAfterReset"));
        assertEquals("read -1, then Broken pipe", once("writeAfterPeerClosed"));
        assertEquals("timed out after 25 ms", once("readTimeout"));
        assertEquals("got 12", once("halfClose"));
        assertEquals("woken, 0 selected", once("selectorWakeup"));
        assertEquals("bound true port 4243, 1 selected, accepted true, channel open false", once("bindThroughSocket"));
        // Before: the view stayed unconnected ("after false port 0 local false", then "Socket is not connected").
        assertEquals("before false null, after true port 4244 local true same true, input shut true, closed true channel open false",
                once("socketBeforeConnect"));
    }

    @Test
    void aReadIsNotAMessage() {
        only("echo hello, world", Echo.class, "NONE");
        fails("echo hello, world", Echo.class, "READ_ONCE");
    }

    @Test
    void framesAreDecodedWhereverReadsEnd() {
        only("a,bb,ccc", Framing.class, "NONE");
        for (String bug : new String[] {"ONE_FRAME_PER_READ", "NO_CUMULATION", "HEADER_ASSUMED"}) {
            fails("a,bb,ccc", Framing.class, bug);
        }
    }

    /** Clearing the wake-up flag after the queue check loses a wake-up only in a narrow window: random runs finish. */
    @Test
    void anEventLoopThatClearsItsWakeUpLateFinishesItsRandomRuns() {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < 6; seed++) {
            seen.add(Scenario.of(EventLoop.class, "scenario", "CLEAR_AFTER_CHECK").run(Oracle.random(seed, 0.3)).kind().toString());
        }
        assertEquals(Set.of("FINISHED"), seen);
    }

    @Test
    void theEventLoopNeverLosesATaskOrAWrite() {
        only("PING", EventLoop.class, "NONE");
        for (String bug : new String[] {"NO_WAKEUP", "IGNORE_PARTIAL_WRITE"}) {
            fails("PING", EventLoop.class, bug);
        }
    }

    @Test
    void blindRetriesDuplicateADeposit() {
        // A reset or a late reply fails a call that was applied: a blind retry applies it again.
        Scenario idempotent = Scenario.of(examples.net.Retries.class, "scenario", "IDEMPOTENT").networkLatency(Duration.ZERO, Duration.ofMillis(30)).networkResets(0.02);
        for (int seed = 0; seed < 40; seed++) {
            String o = idempotent.run(Oracle.random(seed, 0.3)).label();
            org.junit.jupiter.api.Assertions.assertTrue(o.endsWith("balance=10") || o.equals("gave up, balance=0"), o);
        }
        Scenario naive = Scenario.of(examples.net.Retries.class, "scenario", "NAIVE").networkLatency(Duration.ZERO, Duration.ofMillis(30)).networkResets(0.02);
        Outcome twice = null;
        for (int seed = 0; seed < 100 && twice == null; seed++) {
            Outcome o = naive.run(Oracle.random(seed, 0.3));
            twice = o.label().endsWith("balance=20") || o.label().endsWith("balance=30") ? o : null;
        }
        assertNotNull(twice, "NAIVE never deposited twice");
        assertEquals(twice.label(), naive.replay(twice.schedule()).label());
    }

    @Test
    void reverseLookupsAreTheRunsNotTheResolvers() {
        long t = System.nanoTime();
        Outcome o = Scenario.of(examples.net.ReverseLookup.class, "names").run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals("db db db 10.200.0.9 10.200.0.9 db localhost", o.label());
        org.junit.jupiter.api.Assertions.assertTrue(System.nanoTime() - t < 5_000_000_000L, "a reverse lookup reached the host's resolver?");
    }

    private static String closing(String method) {
        return Scenario.of(examples.net.Closing.class, method).run(Oracle.usual()).label();
    }

    /** Linux resets the connections a listener had queued: the client reads that, and doesn't wait for ever. */
    @Test
    void closingAListenerResetsWhatItHadNotAccepted() {
        assertEquals("Connection reset", closing("unaccepted"));
    }

    @Test
    void portsAreGivenOutAgainOnceTheyRunOut() {
        assertEquals("49152 held, then 49153 to 65535", closing("manyPorts"));
    }

    @Test
    void aSearchFindsEitherThreadsPortFirstAndATimeoutAgainstADatagram() {
        assertEquals(Set.of("in order", "the other way round"), found("twoPorts"));
        assertEquals(Set.of("received", "timed out"), found("receiveOrTimeout"));
    }

    private static String selecting(String method) {
        return Scenario.of(examples.net.Selecting.class, method).run(Oracle.usual()).label();
    }

    private static Set<String> selectingFinds(String method) {
        return Scenario.of(examples.net.Selecting.class, method)
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES, 5000)
                .outcomes()
                .keySet();
    }

    /** As the JDK's selector, which reads the keys as a select begins: a forgotten wakeup shows. */
    @Test
    void aSelectDoesNotSeeWhatChangesWhileItWaits() {
        assertEquals("0 1", selecting("interestWithoutWakeup"));
        assertEquals("0 1", selecting("registerWithoutWakeup"));
        assertEquals(Set.of("seen", "not seen"), selectingFinds("interestAsItSelects"));
    }

    /** {@code isOpen()} is a step on the channel, which its close changes: a search that prunes has it before the close and after. */
    @Test
    void aChannelIsFoundOpenAfterWhatCameBeforeItsClose() {
        Set<String> all = Set.of("0 open", "1 open", "1 closed", "0 closed");
        assertEquals(all, selectingFinds("openAfterWrite"));
        assertEquals(
                all,
                Scenario.of(examples.net.Selecting.class, "openAfterWrite")
                        .explore(2, nz.rd.determino.run.Reduction.NONE, 5000)
                        .outcomes()
                        .keySet());
    }

    @Test
    void selectorsAndChannelsRefuseWhatTheJdksDo() {
        assertEquals(
                "ready 4 10 UnsupportedOperationException IllegalBlockingModeException true CancelledKeyException"
                        + " false",
                selecting("contract"));
        assertEquals("AsynchronousCloseException ", selecting("closedWhileReading"));
        assertEquals("IllegalBlockingModeException true", selecting("acceptWithoutBlocking"));
    }

    /** As the JDK's: the first failure closed it. */
    @Test
    void aSocketWhoseConnectFailedCannotConnect() {
        assertEquals("ConnectException SocketException false", closing("connectAgain"));
    }

    @Test
    void eachHostHasItsAddressAndWhatIsNoHostHasNone() {
        assertEquals("10.0.0.1 unknown unknown unknown unknown unknown", closing("addresses"));
    }

    /** The clock goes on to when a timed cut heals, and the main host is "localhost" to {@code Guest.cut}. */
    @Test
    void aConnectWaitsForACutToHeal() {
        assertEquals("connected after 100 ms", closing("connectAcrossACut"));
    }

    private static Set<String> found(String method) {
        return Scenario.of(examples.net.Closing.class, method)
                .explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES, 5000)
                .outcomes()
                .keySet();
    }

    /** An option's hash is the host JVM's own, so a hash set of them would have another order on each JVM. */
    @Test
    void socketsListTheirOptionsInOneOrder() {
        assertEquals(
                "[SO_RCVBUF, SO_REUSEADDR, IP_TOS] [SO_RCVBUF, SO_REUSEPORT, SO_REUSEADDR, SO_INCOMING_NAPI_ID,"
                        + " TCP_KEEPCOUNT, TCP_KEEPIDLE, TCP_KEEPINTERVAL, TCP_QUICKACK]",
                Scenario.of(examples.net.Selecting.class, "options")
                        .run(Oracle.usual())
                        .label());
    }

    @Test
    void aSubclassOfASocketAddressTakesItsHostsAddressFromTheRun() {
        assertEquals(
                "localhost/127.0.0.1:80 true",
                Scenario.of(examples.release.OwnRandoms.class, "address")
                        .run(Oracle.usual())
                        .label());
    }
}
