package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.JvmSettings;
import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Who sees a setting of the JVM's sees what was written before it was set: "0" was found, for each of these. */
class JvmSettingsTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Thread.setDefaultUncaughtExceptionHandler",
                "Thread.setUncaughtExceptionHandler",
                "Locale.setDefault",
                "TimeZone.setDefault",
                "CookieHandler.setDefault",
                "ProxySelector.setDefault",
                "System.setProperty"
            })
    void aSettingHandsOverWhatWasWrittenBefore(String through) {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM}) {
            SearchResult r = Scenario.of(JvmSettings.class, "handedOver", through)
                    .memoryModel(model)
                    .explore(2);
            assertTrue(r.complete(), r.toString());
            assertEquals(Set.of("-", "1"), r.outcomes().keySet(), model.toString());
        }
    }

    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aHandlerFindsWhatWasWrittenBeforeItWasSet(MemoryModel model) {
        SearchResult r =
                Scenario.of(JvmSettings.class, "handlerRun").memoryModel(model).explore(2);
        assertEquals(Set.of("-", "1"), r.outcomes().keySet());
    }
}
