package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a thread did before it changed the disk is seen by a thread that sees the change, under a processor's model. Java's
 * own promises nothing, so under it a field handed over by a file is still a race.
 */
@Tag("reproducer")
class FileSignalsTest {
    /** Every weak model gave "true 0" too: under X86_64 for all but {@code written}, where a monitor of the JDK's is in the way. */
    @ParameterizedTest
    @ValueSource(strings = {"created", "moved", "deleted", "openedByAStream", "grown", "written"})
    void whoSeesAChangeToTheDiskSeesWhatWasStoredBeforeIt(String program) {
        for (MemoryModel model : new MemoryModel[] {
            MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER
        }) {
            assertEquals(Set.of("false 0", "false 1", "true 1"), search(program, model), program + " under " + model);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"created", "grown", "written"})
    void theLanguagePromisesNoOrderThroughAFile(String program) {
        assertEquals(Set.of("false 0", "false 1", "true 0", "true 1"), search(program, MemoryModel.JMM));
    }

    /**
     * Files that have nothing to do with each other hand nothing over, so in Java's terms the plain flag beside them is a race.
     * But each call ends in a native method, a full barrier in its thread, so on a processor who sees the flag sees the data.
     */
    @Test
    void filesOfTheirOwnOrderOnlyTheThreadThatCalls() {
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), search("filesOfTheirOwn", MemoryModel.JMM));
        for (MemoryModel model : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER}) {
            assertEquals(Set.of("0 0", "0 1", "1 1"), search("filesOfTheirOwn", model), model.name());
        }
    }

    private static Set<String> search(String program, MemoryModel model) {
        SearchResult found = Scenario.of(examples.files.FileSignals.class, program)
                .memoryModel(model)
                .explore(2, Reduction.NEEDED_DEPARTURES, 5_000);
        assertTrue(found.complete(), () -> program + " under " + model + ": " + found);
        return new TreeSet<>(found.outcomes().keySet());
    }
}
