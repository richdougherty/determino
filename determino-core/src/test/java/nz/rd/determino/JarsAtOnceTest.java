package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.JarsAtOnce;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Opening a jar takes steps while the JDK holds a lock: it was a real one, which ended the run in LOST_CONTROL. */
class JarsAtOnceTest {
    @Test
    void ofTwoThatOpenAJarOneFindsItOpen() {
        assertEquals(
                Set.of("opened, open already", "open already, opened"),
                Scenario.of(JarsAtOnce.class, "bothOpen").explore(2).outcomes().keySet());
        assertEquals(
                Set.of("found", "not yet"),
                Scenario.of(JarsAtOnce.class, "oneFindsIt").explore(2).outcomes().keySet());
    }
}
