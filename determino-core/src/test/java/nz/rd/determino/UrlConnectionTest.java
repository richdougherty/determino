package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.net.UrlConnections;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The JDK's {@code HttpURLConnection} runs inside, on the run's sockets, threads and clock. */
class UrlConnectionTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "get", "post", "redirected", "errors", "timedOut", "defaults", "proxied", "keptAlive", "twoAtOnce", "refused"
            })
    void asOnAJvm(String program) throws Exception {
        Object jvm = UrlConnections.class.getMethod(program).invoke(null);
        Scenario s = Scenario.of(UrlConnections.class, program);
        for (int seed = -1; seed < 10; seed++) {
            Outcome o = s.run(seed < 0 ? Oracle.usual() : Oracle.random(seed, 0.1));
            assertEquals("FINISHED " + jvm, o.toString(), "seed " + seed);
        }
    }
}
