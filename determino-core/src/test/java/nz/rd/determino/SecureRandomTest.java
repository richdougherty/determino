package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.security.Tls;
import java.io.InputStream;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A SecureRandom is the run's, the same in every run and different under another salt (the run's randomness is
 * seeded from its own sequence, varied by the hash salt), and still a real SecureRandom, so the JDK's TLS takes it.
 */
@Tag("reproducer")
class SecureRandomTest {
    static String run(long salt, String method, Object... args) {
        Outcome o = Scenario.of(Tls.class, method, args).memoryModel(MemoryModel.X86_64).hashSalt(salt).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return o.label();
    }

    static byte[] keystore(String name) throws Exception {
        try (InputStream in = SecureRandomTest.class.getResourceAsStream("/tls/" + name)) {
            return in.readAllBytes();
        }
    }

    @Test
    void aRunReplaysEverySecureRandomAndASaltChangesThem() {
        String one = run(1, "secureRandoms");
        assertEquals(one, run(1, "secureRandoms"));
        assertNotEquals(one, run(2, "secureRandoms"));
        assertTrue(one.endsWith(" true"), one);
    }

    /** A TLS handshake and a message each way replay byte for byte for a salt, and change with it. */
    @Test
    void aTlsHandshakeReplaysByteForByte() throws Exception {
        for (String key : new String[] {"ed25519.p12", "ec.p12"}) {
            byte[] p12 = keystore(key);
            for (String protocol : new String[] {"TLSv1.3", "TLSv1.2"}) {
                String one = run(1, "handshakeRecords", p12, protocol);
                assertTrue(one.startsWith(protocol + ": hello from the client / hello from the server;"), one);
                assertEquals(one, run(1, "handshakeRecords", p12, protocol), key + " " + protocol);
                assertNotEquals(one, run(2, "handshakeRecords", p12, protocol), key + " " + protocol);
            }
        }
    }

    /** Outside a run, in the same JVM, TLS is as random as ever. */
    @Test
    void hostThreadsKeepRealRandomness() throws Exception {
        byte[] ec = keystore("ec.p12");
        run(1, "handshakeRecords", ec, "TLSv1.3");
        String one = Tls.handshakeRecords(ec, "TLSv1.3");
        String two = Tls.handshakeRecords(ec, "TLSv1.3");
        assertTrue(one.startsWith("TLSv1.3: hello from the client / hello from the server;"), one);
        assertNotEquals(one, two);
    }

    /** A program's subclass of {@code SecureRandom}, and a generator made by reflection, take their seeds from the run. */
    @Test
    void subclassesAndReflectionGetTheRunsSeedsToo() {
        for (String method : new String[] {"subclass", "reflection"}) {
            Scenario s = Scenario.of(examples.release.OwnRandoms.class, method);
            String first = s.run(Oracle.usual()).label();
            assertTrue(first.matches("(-?\\d+ ?)+( ?true)?"), first);
            assertEquals(first, s.run(Oracle.usual()).label());
        }
    }

    /** What {@code Random::new} or {@code Thread::new} makes is as what {@code new} makes: seeds and names of the run's. */
    @Test
    void referencesToConstructorsGetTheRunsSeedsAndNamesToo() {
        Scenario s = Scenario.of(examples.release.OwnRandoms.class, "constructorReferences");
        String first = s.run(Oracle.usual()).label();
        assertTrue(first.matches("(-?\\d+ ){4}Thread-0"), first);
        assertEquals(first, s.run(Oracle.usual()).label());
        assertEquals(
                "true localhost/127.0.0.1:80",
                Scenario.of(examples.release.OwnRandoms.class, "addressReference")
                        .run(Oracle.usual())
                        .label());
    }
}
