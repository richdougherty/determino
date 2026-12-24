package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * java.io's streams shared by two threads ({@link examples.jdk.SharedStreams}): the JDK's code holds its lock (an
 * {@code InternalLock}, or the stream's monitor) while it calls the program's stream, which takes steps. The lock is
 * the run's: a thread that finds it held waits in the schedule, as on a JVM, instead of blocking for real (which ended
 * every such run LOST_CONTROL), and each call comes out whole.
 */
class SharedStreamsTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "outputStreamWriter",
        "bufferedWriter",
        "printWriter",
        "writerSubclass",
        "clientSideLocking",
        "printStream",
        "bufferedOutputStream",
        "bufferedReader",
        "lineNumberReader",
        "inputStreamReader",
        "bufferedInputStream"
    })
    void aSharedStreamsLockIsTheRuns(String method) {
        for (long seed = 0; seed < 4; seed++) {
            Outcome o = Scenario.of(examples.jdk.SharedStreams.class, method)
                    .run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), method + " seed " + seed + ": " + o);
            assertEquals("ok", o.label(), method + " seed " + seed);
        }
    }
}
