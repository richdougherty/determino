package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The loop corpus under the settings that must never print what a JVM can't: strict, and the default (detection with
 * stall recovery). Each search's outcomes, with any assumption taken off the label, are a stall or
 * something a JVM can print ({@link LoopCorpus}). Aggressive detection is left out: it can (see
 * {@code LoopHeuristicsTest.aggressiveDetectionCanMakeATimeoutFireThatNeverWould}).
 */
class LoopCorpusTest {
    @Test
    void noSafeSettingPrintsWhatAJvmCant() {
        // Detection off is the survey's (LoopCorpusSurvey): it stalls more, and costs more, but takes nothing for a spin.
        List<LoopCorpus.Setting> safe = LoopCorpus.SETTINGS.stream().filter(s -> s.name().equals("strict") || s.name().startsWith("default")).toList();
        StringBuilder wrong = new StringBuilder();
        for (LoopCorpus.Shape shape : LoopCorpus.SHAPES) {
            for (LoopCorpus.Setting setting : safe) {
                LoopCorpus.Result r = LoopCorpus.measure(shape, setting);
                for (String printed : r.printed()) {
                    if (!printed.startsWith("STEP_LIMIT") && !printed.startsWith("TIME_LIMIT") && !shape.expected().contains(printed)) {
                        wrong.append(shape.name()).append(" under ").append(setting.name()).append(": ").append(printed).append('\n');
                    }
                }
            }
        }
        assertTrue(wrong.isEmpty(), wrong.toString());
    }
}
