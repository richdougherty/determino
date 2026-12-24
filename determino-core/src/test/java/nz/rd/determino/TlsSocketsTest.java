package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.security.TlsSockets;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * TLS sockets: the JDK's SSLEngine over the sandbox's own connections ({@code SSLContext}'s factories), so a program
 * written for {@code SSLSocket} runs, and every byte of its handshake replays.
 */
class TlsSocketsTest {
    private static Outcome run(Oracle o, long salt, String method, Object... args) {
        return Scenario.of(TlsSockets.class, method, args).hashSalt(salt).run(o);
    }

    @Test
    void aClientAndServerTalkOverTlsSockets() throws Exception {
        byte[] p12 = SecureRandomTest.keystore("ec.p12");
        for (String protocol : new String[] {"TLSv1.3", "TLSv1.2"}) {
            for (boolean layered : new boolean[] {false, true}) {
                Outcome o = run(Oracle.usual(), 1, "echo", p12, protocol, layered);
                assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
                assertTrue(o.label().startsWith(protocol + " server read hello, client read echo hello ("), o.label());
            }
        }
    }

    @Test
    void twoClientThreadsInOneHandshake() throws Exception {
        // A reader in its handshake, waiting for a late server, and a writer starting: as SSLSocketImpl's locks
        // have it, the writer waits for the reader's handshake, and the two never use the engine's input or output
        // at once. Both get their lines, and the server reads one. Under random schedules too: without the locks,
        // seed 56 (p 0.3) interleaved them and the server saw a bad record (bad_record_mac).
        byte[] p12 = SecureRandomTest.keystore("ec.p12");
        Outcome o = run(Oracle.usual(), 1, "twoThreads", p12);
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        assertEquals("read echo hello | again, server hello", o.label());
        assertTrue(o.uncaught().isEmpty(), o.uncaught().toString());
        for (long seed = 1; seed <= 80; seed++) {
            Outcome r = run(Oracle.random(seed, seed % 2 == 0 ? 0.3 : 0.05), 1, "twoThreads", p12);
            assertEquals("read echo hello | again, server hello", r.label(), "seed " + seed);
        }
    }

    @Test
    void aRunReplaysUnderAnySchedule() throws Exception {
        byte[] p12 = SecureRandomTest.keystore("ec.p12");
        for (int seed = 0; seed < 5; seed++) {
            Outcome o = run(Oracle.random(seed, 0.3), 1, "echo", p12, "TLSv1.3", false);
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
            Outcome again = Scenario.of(TlsSockets.class, "echo", p12, "TLSv1.3", false).hashSalt(1).replay(o.schedule());
            assertEquals(o.label(), again.label());
            assertEquals(o.steps(), again.steps(), "seed " + seed + ": the same run, step for step");
        }
        assertNotEquals(null, run(Oracle.usual(), 2, "echo", p12, "TLSv1.3", false).label());
    }

    /** They were refused: a server that lists the cipher suites as its classes load (ZooKeeper 3.9.4) didn't start. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void theDefaultFactoriesAreTheRuns() {
        assertEquals(TlsSockets.defaultFactories(), run(Oracle.usual(), 1, "defaultFactories").label());
    }
}
