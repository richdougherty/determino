package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.env.SharedSettings;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** System properties and the JVM's defaults, which a program's threads share as they do a static field. */
@Tag("reproducer")
class SharedSettingsTest {
    /** Each thread may see what the other set, or not: a search that drops needless runs finds every way. */
    @Test
    void aSearchFindsWhoSetWhatFirst() {
        assertEquals(Set.of("1 1", "1 null", "null 1"), outcomes("properties"));
        assertEquals(Set.of("Asia/Tokyo en_US", "Asia/Tokyo fr_FR", "UTC fr_FR"), outcomes("localeAndZone"));
    }

    private static Set<String> outcomes(String method) {
        return Scenario.of(SharedSettings.class, method)
                .explore(2, Reduction.NEEDED_DEPARTURES, 5000)
                .outcomes()
                .keySet();
    }

    @Test
    void setPropertiesTakesTheObjectItself() {
        assertEquals(
                "1, 1 2 true, null Linux",
                Scenario.of(SharedSettings.class, "setProperties").run(Oracle.usual()).label());
    }
}
