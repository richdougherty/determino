package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * java.net sockets between nodes, engine-side: connections as pipes that are agents, reads that may return less than
 * arrived, connections that close when a process dies and go silent when its host loses power, partitions.
 */
class SocketsTest {
    private static final String ECHO = "examples.net.EchoNodes";

    private static Cluster cluster(String serverMode, String clientWhat) {
        return Cluster.of(examples.net.EchoNodes.class)
                .node("server", ECHO, "server", serverMode)
                .node("client", ECHO, "client", "server", clientWhat);
    }

    private static final Cluster.Harness SIMPLE = h -> {
        h.start("server");
        h.receive(); // listening
        h.start("client");
        h.emit(h.receive());
    };

    @Test
    void anEchoAcrossNodes() {
        assertEquals("echo a,echo b", cluster("lines", "echo").run(Oracle.usual(), SIMPLE).label());
    }

    @Test
    void nobodyListeningIsRefused() {
        String o = cluster("lines", "refused").run(Oracle.usual(), SIMPLE).label();
        assertTrue(o.startsWith("ConnectException: Connection refused"), o);
    }

    @Test
    void aReadReturnsWhatHasArrivedOrLess() {
        SearchResult r = cluster("oneread", "hello").explore(1, Reduction.NEEDED_DEPARTURES, SIMPLE);
        assertTrue(r.outcomes().containsKey("got hello"), r.outcomes().keySet().toString());
        // One read isn't one message: the bug, found at one departure, and its run replays. The server then closes
        // with bytes unread, which resets the connection; the client reads the reply that had arrived, as on Linux.
        String partial = r.outcomes().keySet().stream().filter(o -> !o.equals("got hello")).findFirst().orElseThrow();
        assertTrue(partial.equals("got h") || partial.equals("got he") || partial.equals("SocketException: Connection reset"), partial);
        assertEquals(partial, cluster("oneread", "hello").run(Oracle.replay(r.schedules().get(partial), false), SIMPLE).label());
    }

    private static Cluster.Harness thenServer(String what) {
        return h -> {
            h.start("server");
            h.receive();
            h.start("client");
            h.receive(); // connected
            switch (what) {
                case "kill" -> h.kill("server");
                case "power" -> h.powerOff("server");
                case "cut" -> h.cut("client", "server");
                default -> {}
            }
            h.send("client", "go");
            h.emit(h.receive());
        };
    }

    /**
     * A reset keeps what has arrived, as on Linux: the server reads part of the message (one departure), replies and
     * closes with the rest unread, which resets the connection, and the client still reads the reply. Only a second
     * departure, the reset overtaking a reply that hadn't left the server (Linux discards it), loses it.
     */
    @Test
    void aResetKeepsAReplyThatHasArrived() {
        SearchResult one = cluster("oneread", "hello").explore(1, Reduction.NEEDED_DEPARTURES, SIMPLE);
        assertFalse(one.outcomes().containsKey("SocketException: Connection reset"), one.outcomes().keySet().toString());
        SearchResult two = cluster("oneread", "hello").explore(3, Reduction.NEEDED_DEPARTURES, SIMPLE);
        assertTrue(two.outcomes().containsKey("SocketException: Connection reset"), two.outcomes().keySet().toString());
    }

    @Test
    void aKilledPeerClosesAPoweredOffOneGoesSilent() {
        assertEquals("echo a", cluster("lines", "wait").run(Oracle.usual(), thenServer("nothing")).label());
        // Its operating system closes the connection: the client reads the end of the stream.
        assertEquals("end of stream", cluster("lines", "wait").run(Oracle.usual(), thenServer("kill")).label());
        // Nothing is sent: the client waits until its read times out.
        assertEquals("timed out", cluster("lines", "wait").run(Oracle.usual(), thenServer("power")).label());
        // Across a cut link nothing arrives either, until it heals.
        assertEquals("timed out", cluster("lines", "wait").run(Oracle.usual(), thenServer("cut")).label());
    }

    /**
     * Data for a killed process's socket is answered with a reset by its host, which is still up, so a later write
     * fails, as heartbeats and replication streams rely on; a powered-off host answers nothing and writes go on.
     */
    @Test
    void writesToAKilledPeerFailAndToAPoweredOffOneDoNot() {
        String killed = cluster("lines", "writes").run(Oracle.usual(), thenServer("kill")).label();
        assertTrue(killed.startsWith("SocketException: "), killed);
        assertEquals("wrote all", cluster("lines", "writes").run(Oracle.usual(), thenServer("power")).label());
    }

    @Test
    void everyRunReplaysAndSearchFindsTheRaceWithAKill() {
        SearchResult r = cluster("lines", "wait").explore(1, Reduction.NEEDED_DEPARTURES, thenServer("kill"));
        for (var e : r.schedules().entrySet()) {
            Outcome again = cluster("lines", "wait").run(Oracle.replay(e.getValue(), false), thenServer("kill"));
            assertEquals(e.getKey(), again.label());
        }
        assertTrue(r.outcomes().keySet().containsAll(Set.of("end of stream")), r.outcomes().keySet().toString());
    }

    @Test
    void aConnectionMayResetAndALinkMayBeCut() {
        // Each a Resolve choice: searched, and replayed from the run's departures.
        Cluster resets = cluster("lines", "echo").networkResets(0.5);
        SearchResult r = resets.explore(1, Reduction.NEEDED_DEPARTURES, SIMPLE);
        assertTrue(r.outcomes().keySet().stream().anyMatch(o -> o.contains("Connection reset")), r.outcomes().keySet().toString());
        for (var e : r.schedules().entrySet()) {
            assertEquals(e.getKey(), resets.run(Oracle.replay(e.getValue(), false), SIMPLE).label());
        }
        assertEquals("echo a,echo b", cluster("lines", "echo").networkResets(0).run(Oracle.random(1, 0.5), SIMPLE).label());
        // A cut longer than the client's read timeout: it times out, as with a cut the harness makes.
        Cluster cuts = cluster("lines", "wait").networkPartitions(0.5, Duration.ofSeconds(60));
        SearchResult c = cuts.explore(1, Reduction.NEEDED_DEPARTURES, thenServer("nothing"));
        assertTrue(c.outcomes().keySet().containsAll(Set.of("echo a", "timed out")), c.outcomes().keySet().toString());
        assertEquals("timed out", cuts.run(Oracle.replay(c.schedules().get("timed out"), false), thenServer("nothing")).label());
    }

    /** HttpCore's reactor asks it as it starts: the JDK's own code knew no such socket as the run's. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void theOlderWayToASocketsOptionsGoesToTheRunsSockets() throws Exception {
        assertEquals(
                examples.net.OldSocketOptions.run(),
                Scenario.of(examples.net.OldSocketOptions.class, "run")
                        .run(nz.rd.determino.run.Oracle.usual())
                        .label());
    }
}
