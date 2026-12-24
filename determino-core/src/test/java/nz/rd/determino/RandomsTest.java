package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import examples.env.Randoms;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Random values and the names of temporary files, which the run gives out in turn. */
@Tag("reproducer")
class RandomsTest {
    /** Which thread asks first can be seen in what each gets: a search that drops needless runs still finds both ways. */
    @ParameterizedTest
    @ValueSource(strings = {"temporaryFiles", "randoms", "mathRandoms", "uuids"})
    void aSearchFindsEitherThreadFirst(String method) {
        Scenario s = Scenario.of(Randoms.class, method);
        Set<String> all = s.explore(2, Reduction.NONE, 5000).outcomes().keySet();
        assertNotEquals(1, all.size(), all.toString());
        assertEquals(all, s.explore(2, Reduction.NEEDED_DEPARTURES, 5000).outcomes().keySet());
    }

    /** Random bytes the JDK's own code draws, and generators it seeds, are the run's: the same again, another salt's not. */
    @ParameterizedTest
    @ValueSource(strings = {"secretKey", "nonce", "generators", "generatorsByKind"})
    void whatTheJdkDrawsIsTheRuns(String method) {
        String one = run(1, method);
        assertEquals(one, run(1, method));
        assertNotEquals(one, run(2, method));
    }

    /** On the host's threads, in the same JVM, they are as random as ever. */
    @Test
    void theHostsOwnStayRandom() throws Exception {
        run(1, "secretKey");
        run(1, "nonce");
        assertNotEquals(Randoms.secretKey(), Randoms.secretKey());
        assertNotEquals(Randoms.nonce(), Randoms.nonce());
    }

    private static String run(long salt, String method) {
        Outcome o = Scenario.of(Randoms.class, method).hashSalt(salt).run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
        return o.label();
    }
}
