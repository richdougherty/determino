package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.net.HttpServers;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code com.sun.net.httpserver} runs inside, on the run's sockets, threads and clock, as {@code java.net.http} does. */
class HttpServerTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "plain",
                "client",
                "twoAtOnce",
                "stoppedInFlight",
                "handlerThrows",
                "files",
                "filteredAndAuthenticated",
                "chunked",
                "neverStopped"
            })
    void asOnAJvm(String program) throws Exception {
        Object jvm = HttpServers.class.getMethod(program).invoke(null);
        Scenario s = Scenario.of(HttpServers.class, program);
        for (int seed = -1; seed < 10; seed++) {
            Outcome o = s.run(seed < 0 ? Oracle.usual() : Oracle.random(seed, 0.1));
            assertEquals("FINISHED " + jvm, o.toString(), "seed " + seed);
        }
    }

    @Test
    void itServesHttps() throws Exception {
        byte[] p12 = SecureRandomTest.keystore("ec.p12");
        Object jvm = HttpServers.class.getMethod("secure", byte[].class).invoke(null, (Object) p12);
        for (int seed = -1; seed < 3; seed++) {
            Outcome o = Scenario.of(HttpServers.class, "secure", (Object) p12)
                    .run(seed < 0 ? Oracle.usual() : Oracle.random(seed, 0.1));
            assertEquals("FINISHED " + jvm, o.toString(), "seed " + seed);
        }
    }

    @Test
    void itsPropertiesAreEachRunsOwn() {
        for (String[] limit : new String[][] {{"1", "refused"}, {"9", "answered"}, {"1", "refused"}}) {
            Outcome o = Scenario.of(HttpServers.class, "limited", limit[0]).run(Oracle.usual());
            assertEquals("FINISHED " + limit[1], o.toString());
        }
    }

    /** Nor does a handler that waits for good keep the run from having finished, once the test has returned. */
    @Test
    void aHandlerThatIsStuckIsLeftBehind() {
        assertEquals("FINISHED x", Scenario.of(HttpServers.class, "handlerStuck").run(Oracle.usual()).toString());
    }

    @Test
    void aRaceBetweenTwoRequestsIsFound() {
        Scenario s = Scenario.of(HttpServers.class, "lostCount");
        boolean lost = false;
        for (int seed = 0; seed < 100 && !lost; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o::toString);
            lost = Integer.parseInt(o.label()) < 20;
        }
        assertTrue(lost);
    }
}
