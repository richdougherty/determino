package nz.rd.determino.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.List;
import nz.rd.determino.MemoryModel;
import org.junit.jupiter.api.Test;

/** {@link Domain}: each kind of value read from its text and written back, the same for every surface. */
class DomainTest {
    @Test
    void eachDomainReadsWhatItWrites() {
        assertEquals(4, Domain.INT.parse(" 4 "));
        assertEquals("4", Domain.INT.text(4));
        assertEquals(false, Domain.BOOLEAN.parse("false"));
        assertEquals(Duration.ofMillis(500), Domain.DURATION.parse("500ms"));
        assertEquals(Duration.ofSeconds(1), Domain.DURATION.parse("PT1S"));
        assertEquals(Duration.ofMillis(500), Domain.DURATION.parse(Domain.DURATION.text(Duration.ofMillis(500))));
        assertEquals(MemoryModel.ARM64, Domain.of(MemoryModel.class).parse("arm64"));
        assertEquals(List.of(Duration.ofMillis(1), Duration.ofMillis(5)),
                Domain.list(Domain.DURATION, 2).parse("1ms, 5ms"));
    }

    @Test
    void aValueOutsideTheDomainIsRefused() {
        // In the domain's own words (it used to be Java's "For input string: "four""), with Java's as the cause.
        IllegalArgumentException notANumber = assertThrows(IllegalArgumentException.class, () -> Domain.INT.parse("four"));
        assertEquals("a whole number, not four", notANumber.getMessage());
        assertEquals(NumberFormatException.class, notANumber.getCause().getClass());
        assertThrows(IllegalArgumentException.class, () -> Domain.BOOLEAN.parse("yes"));
        assertEquals(
                "give 2 values, comma-separated",
                assertThrows(IllegalArgumentException.class, () -> Domain.list(Domain.INT, 2).parse("1"))
                        .getMessage());
        assertEquals(
                "a duration is a number and a unit (500ms, 2s), or ISO-8601 (PT1S), not soon",
                assertThrows(IllegalArgumentException.class, () -> Domain.DURATION.parse("soon"))
                        .getMessage());
    }
}
