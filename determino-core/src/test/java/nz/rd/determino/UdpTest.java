package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * UDP between nodes: whole datagrams, which may be lost, duplicated or reordered. On one host, a datagram channel and
 * socket.
 */
@Tag("reproducer")
class UdpTest {
    private static final String UDP = "examples.net.UdpNodes";

    private static Cluster cluster(String serverMethod, String what) {
        return Cluster.of(examples.net.UdpNodes.class).node("server", UDP, serverMethod).node("client", UDP, "client", "server", what);
    }

    /** Starts the server, then the client; the result is the server's report, or the client's. */
    private static Cluster.Harness harness(boolean serverReports) {
        return h -> {
            h.start("server");
            h.receive(); // bound
            h.start("client");
            String client = h.receive();
            h.emit(serverReports ? h.receive() : client);
        };
    }

    @Test
    void datagramsArriveWhole() {
        assertEquals("pong from server:53", cluster("echo", "ping").run(Oracle.usual(), harness(false)).label());
        assertEquals("timed out", cluster("echo", "nobody").run(Oracle.usual(), harness(false)).label());
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < 20; seed++) {
            seen.add(cluster("collect", "sequence").run(Oracle.randomOutcomes(seed), harness(true)).label());
        }
        assertEquals(Set.of("0,1,2,3,4"), seen); // A perfect network, the threads in their usual order.
    }

    private static void finds(Cluster c, Predicate<String> outcome, String what) {
        for (int seed = 0; seed < 100; seed++) {
            Outcome o = c.run(Oracle.random(seed, 0.3), harness(true));
            if (outcome.test(o.label())) {
                assertEquals(o.label(), c.run(Oracle.replay(o.schedule(), false), harness(true)).label(), what + ": its schedule replays");
                return;
            }
        }
        assertNotNull(null, what + " never found");
    }

    @Test
    void datagramsMayBeLostDuplicatedOrReordered() {
        Cluster plain = cluster("collect", "sequence");
        finds(plain.datagrams(0.2, 0), o -> o.split(",").length < 5, "loss");
        finds(plain.datagrams(0, 0.2), o -> o.split(",").length > 5, "duplication");
        // Each datagram is an agent of its own: the schedule reorders them.
        finds(plain, o -> !o.equals("0,1,2,3,4") && o.split(",").length == 5, "reordering");
    }

    @Test
    void aDatagramChannelUnderASelectorEchoes() {
        Cluster c = Cluster.of(examples.net.UdpNodes.class).node("server", UDP, "selectorEcho").node("client", UDP, "channelClient", "server");
        Cluster.Harness h = harness(false);
        Outcome usual = c.run(Oracle.usual(), h);
        assertEquals("pong from server/10.", usual.label().substring(0, "pong from server/10.".length()), usual.toString());
        assertEquals(java.util.Set.of(usual.label()), c.explore(2, nz.rd.determino.run.Reduction.NEEDED_DEPARTURES, h).outcomes().keySet());
    }

    /** A datagram channel and socket on one host: an echo, a connected channel, a receive with nothing bound, a sequence. */
    @Test
    void udpChannelsAndSocketsOnOneHost() {
        for (String[] c : new String[][] {{"echo", "pong from 10.0.0.1:53"}, {"channels", "echo hi (connected true, socket port 49152)"},
                {"unbound", "timed out"}, {"sequence", "0,1,2,3,4"}}) {
            Outcome o = Scenario.of(examples.net.Udp.class, c[0]).run(Oracle.usual());
            assertEquals(Outcome.Kind.FINISHED, o.kind(), c[0] + ": " + o.label());
            assertEquals(c[1], o.label(), c[0]);
        }
    }

    private static String datagrams(String method) {
        return Scenario.of(examples.net.Datagrams.class, method).run(Oracle.usual()).label();
    }

    /** Each line is what JDK 21 gives. */
    @Test
    void datagramSocketsDoWhatTheJdksDo() {
        assertEquals("1 hel", datagrams("packetLength"));
        assertEquals("SocketTimeoutException 100", datagrams("connectedReceive"));
        assertEquals(
                "9 AlreadyConnectedException IllegalArgumentException IllegalBlockingModeException true -1 null 0 true",
                datagrams("states"));
    }

    /**
     * {@code DatagramChannel.socket()} doesn't bind the channel. It did, so a program that asks for the socket (to set
     * its options, as an NIO library may) and then binds the channel ended in an {@code AlreadyBoundException}.
     */
    @Test
    void aChannelsSocketIsBoundWhenTheChannelIs() throws Exception {
        String jvm = examples.net.Datagrams.unboundChannelsSocket();
        assertEquals("false 0 null ok true true SocketException true AlreadyBoundException", jvm);
        assertEquals(jvm, datagrams("unboundChannelsSocket"));
    }
}
