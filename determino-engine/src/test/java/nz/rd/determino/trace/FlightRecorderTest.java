package nz.rd.determino.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** {@link FlightRecorder#captureJul}. */
@Tag("reproducer")
class FlightRecorderTest {
    private static List<String> messages(FlightRecorder r) {
        return r.snapshot().events().stream().map(TraceEvent::message).toList();
    }

    private static FlightRecorder recorder() {
        FlightRecorder r = new FlightRecorder(1 << 10);
        r.on(true);
        return r;
    }

    @Test
    void parametersGoWhereTheMessageNamesThem() {
        FlightRecorder r = recorder();
        r.captureJul("capture.order", Level.FINE);
        Logger log = Logger.getLogger("capture.order");
        log.log(Level.FINE, "{1} before {0}, {1} again, no {7}", new Object[] {"a", "b"});
        assertEquals(List.of("b before a, b again, no {7}"), messages(r));
    }

    /** java.util.logging forgets a logger nothing holds: a class that got it after the capture was recorded nowhere. */
    @Test
    void theCaptureOutlivesACollection() throws Exception {
        FlightRecorder r = recorder();
        r.captureJul("capture.held", Level.FINE);
        WeakReference<Object> collected = new WeakReference<>(new Object());
        for (int i = 0; i < 100 && collected.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        Logger.getLogger("capture.held").fine("still here");
        assertEquals(List.of("still here"), messages(r));
    }
}
