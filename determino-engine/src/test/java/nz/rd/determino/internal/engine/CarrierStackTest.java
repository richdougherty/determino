package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The stack size that a JVM's arguments ask for, which a run's threads keep to if it is larger than theirs. */
class CarrierStackTest {
    @Test
    void theLastSizeGivenCounts() {
        assertEquals(0, Carrier.asTheJvmIsTold(List.of("-Xmx1g", "-Xssx")));
        assertEquals(64L << 20, Carrier.asTheJvmIsTold(List.of("-Xss64m")));
        assertEquals(2_097_152, Carrier.asTheJvmIsTold(List.of("-Xss64m", "-Xss2097152")));
        assertEquals(32L << 20, Carrier.asTheJvmIsTold(List.of("-Xss512k", "-XX:ThreadStackSize=32768")));
    }
}
