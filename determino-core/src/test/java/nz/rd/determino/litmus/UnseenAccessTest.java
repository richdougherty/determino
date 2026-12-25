package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.OwnInitialiser;
import examples.memory.ReadsByTheJvm;
import examples.memory.ReleaseOrder;
import examples.memory.UnseenReads;
import examples.memory.UpdateAgain;
import java.util.Set;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Accesses that don't go by a field's own instructions (a clone, a copy of an array, an atomic's update, a handle's access
 * of an element) give the outcomes that the instructions would, under every memory model.
 */
@Tag("reproducer")
class UnseenAccessTest {
    /** One location has one order for its readers, whoever reads: what a copy has seen, a later read doesn't go behind. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aReadAfterACopyIsNoOlderThanTheCopy(MemoryModel model) {
        Set<String> ordered = Set.of("0 0", "0 1", "1 1");
        for (Edition edition : new Edition[] {Edition.E2026_12_MINIMAL, Edition.E2026_12_TYPICAL}) {
            assertEquals(ordered, outcomes(UnseenReads.class, "cloneThenField", edition, model));
            assertEquals(ordered, outcomes(UnseenReads.class, "arrayCloneThenElement", edition, model));
            assertEquals(ordered, outcomes(UnseenReads.class, "hashThenElement", edition, model));
        }
    }

    /** As after a VarHandle's: the JVM's read through a method handle, or reflection's, is a load like another. */
    @ParameterizedTest
    @EnumSource(value = MemoryModel.class, names = "JMM", mode = EnumSource.Mode.EXCLUDE)
    void aReadAfterAHandlesOrReflectionsIsNoOlder(MemoryModel model) {
        for (String first : new String[] {"varHandle", "getter", "unreflected", "staticGetter", "reflection", "boxedReflection", "varHandlesHandle", "varHandleInvoker", "element", "arrayView", "bufferView", "directView", "viewThenByte",
                "arrayGet", "arrayGetInt", "arrayGetByte", "arrayGetChar", "arrayGetShort", "arrayGetLong", "arrayGetFloat", "arrayGetDouble", "arrayGetBoolean"}) {
            assertEquals(
                    Set.of("0 0", "0 1", "1 1"),
                    outcomes(ReadsByTheJvm.class, first, Edition.E2026_12_MINIMAL, model),
                    first);
        }
    }

    /** A call that is a step on anything, for its locks, reads the array it is given as any other: it gave "1 0" under ARM64. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aReadAfterASynchronisingCallsIsNoOlder(MemoryModel model) {
        for (String call : new String[] {
            "StringBuffer.append",
            "StringBuffer.insert",
            "Formatter.format",
            "UUID.nameUUIDFromBytes",
            "Paths.get",
            "Array.newInstance",
            "new Bidi",
            "OutputStream.write"
        }) {
            assertEquals(
                    Set.of("0 0", "0 1", "1 1"),
                    Scenario.of(ReadsByTheJvm.class, "bySynchronising", call)
                            .edition(Edition.E2026_12_MINIMAL)
                            .memoryModel(model)
                            .explore(2)
                            .outcomes()
                            .keySet(),
                    call);
        }
    }

    /** A read of another field isn't held after the copy: C2 moves it up past the copy's reads as past any others. */
    @Test
    void aReadOfAnotherFieldMayGoBeforeTheCopys() {
        assertEquals(
                Set.of("0 0", "0 1", "1 1", "1 0"),
                outcomes(UnseenReads.class, "cloneThenAnotherField", Edition.E2026_12_TYPICAL, MemoryModel.X86_64));
        assertEquals(
                Set.of("0 0", "0 1", "1 1"),
                outcomes(UnseenReads.class, "cloneThenAnotherField", Edition.E2026_12_MINIMAL, MemoryModel.X86_64));
    }

    /** What was published with a reference is seen through a copy of the reference, as through the reference itself. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void whatACopiedReferencePublishesIsSeen(MemoryModel model) {
        Set<String> published = Set.of("-1", "1");
        assertEquals(published, outcomes(UnseenReads.class, "cloneThenPoint", Edition.E2026_12_TYPICAL, model));
        assertEquals(published, outcomes(UnseenReads.class, "copyOfThenPoint", Edition.E2026_12_TYPICAL, model));
        assertEquals(published, outcomes(UnseenReads.class, "cloneThenFinalPoint", Edition.E2026_12_MINIMAL, model));
    }

    /** A read kept from before is let go at the thread's own write, one in an interface's initialiser too, which is no step. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aThreadSeesWhatAnInitialiserItRanWrote(MemoryModel model) {
        assertEquals(Set.of("0 1"), outcomes(OwnInitialiser.class, "readsWhatItWrote", Edition.E2026_12_MAXIMAL, model));
    }

    /** On ARMv7 a release store's barrier is an instruction of its own, whatever the store is to: R's "2 0" is allowed. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void atomicsAndElementsAreOrderedAsFieldsAre(MemoryModel model) {
        Set<String> fields = outcomes(ReleaseOrder.class, "fields", Edition.E2026_12_MINIMAL, model);
        assertEquals(model != MemoryModel.SEQUENTIAL, fields.contains("2 0"));
        assertEquals(fields, outcomes(ReleaseOrder.class, "atomics", Edition.E2026_12_MINIMAL, model));
        assertEquals(fields, outcomes(ReleaseOrder.class, "elements", Edition.E2026_12_MINIMAL, model));
    }

    /** The JDK's atomics keep the function's result when they find the same value again; its field updaters ask again. */
    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void anUpdateAsksItsFunctionAgainOnlyForAnotherValue(MemoryModel model) {
        Set<String> given = outcomes(UpdateAgain.class, "atomic", Edition.E2026_12_MINIMAL, model);
        assertEquals(Set.of("0", "1", "01", "10", "010"), given);
        assertTrue(outcomes(UpdateAgain.class, "updater", Edition.E2026_12_MINIMAL, model)
                .contains("00"));
    }

    private static Set<String> outcomes(Class<?> program, String method, Edition edition, MemoryModel model) {
        // In full too: under X86_64 a copy's reads weren't told, and only the search with nothing left out showed it.
        Set<String> all = outcomes(program, method, edition, model, Reduction.NONE);
        assertEquals(all, outcomes(program, method, edition, model, Reduction.NEEDED_DEPARTURES));
        return all;
    }

    private static Set<String> outcomes(
            Class<?> program, String method, Edition edition, MemoryModel model, Reduction reduction) {
        SearchResult r = Scenario.of(program, method)
                .edition(edition)
                .memoryModel(model)
                .search()
                .bound(3)
                .reduction(reduction)
                .run();
        assertTrue(r.complete(), r.toString());
        return r.outcomes().keySet();
    }
}
