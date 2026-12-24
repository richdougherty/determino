package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.threads.ClearsItsThread;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Writes through {@code sun.misc.Unsafe} to the fields of a run's own threads. */
@Tag("reproducer")
class ThreadFieldsTest {
    /** JBoss Threads' executors do this after each task; the run ended {@code UNSUPPORTED}. */
    @Test
    void aThreadCanClearItsThreadLocalsAndItsContextClassLoader() throws Exception {
        String expected = "worker's main's a loader; new null no loader; main's main's a loader";
        assertEquals(expected, ClearsItsThread.clearsItself(), "on this JVM");
        for (int run = 0; run < 2; run++) {
            assertEquals(
                    expected,
                    Scenario.of(ClearsItsThread.class, "clearsItself").run(Oracle.usual()).label());
        }
    }

    /** Refused still: another thread's thread-locals, which are in its carrier, and any other field. */
    @Test
    void otherWritesToAThreadAreRefused() {
        for (String method : new String[] {"clearsAnother", "clearsItsName"}) {
            assertEquals(
                    Outcome.Kind.UNSUPPORTED,
                    Scenario.of(ClearsItsThread.class, method).run(Oracle.usual()).kind(),
                    method);
        }
    }
}
