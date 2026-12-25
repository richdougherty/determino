package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.subset.Holders;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A program extends the class of a library that is THREAD_SAFE, so not stepped inside. A call by the program's own type of a
 * method it inherits is a call into the library: a step, and it synchronises. And what the program's code does when the
 * library calls it is published by what the library does next. Each program has the outcomes it has with the library
 * UNDER_TEST, where a search saw a new object without its stores.
 */
@Tag("reproducer")
class ExtendedLibraryTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "itsOwnType",
                "fromInside",
                "super",
                "twoLevelsDown",
                "methodReference",
                "unboundReference",
                "interfacesDefault",
                "static",
                "staticReference",
                "itsField",
                "fieldThenMethod",
                "methodThenField",
                "overrideThatGoesOn",
                "racyOverride",
                "racyOverrideByTheLibrarysType",
                "racyOverrideByItsSuperclass",
                "interfaceBelow",
                "interfacesSuper",
                "interfacesDefaultOfALambda",
                "interfacesDefaultOfALambdaBelow",
                "interfacesDefaultOfAnAnonymousClass",
                "referenceToALambdasDefault",
                "librarysReference",
                "librarysField",
                "jdksReference",
                "locked"
            })
    void everyWayToCallWhatAClassInherits(String way) {
        Map<String, String> other = new TreeMap<>();
        for (MemoryModel model : MemoryModel.values()) {
            Set<String> inside = outcomes(model, Treatment.UNDER_TEST, "by", way);
            // One whose calls don't synchronise is the program's to lock: as it does in "locked" only.
            for (Treatment library : way.equals("locked")
                    ? List.of(Treatment.THREAD_SAFE, Treatment.NOT_THREAD_SAFE)
                    : List.of(Treatment.THREAD_SAFE)) {
                Set<String> outside = outcomes(model, library, "by", way);
                if (!outside.equals(inside)) {
                    other.put(model + " " + library, outside + ", not " + inside);
                }
            }
        }
        assertEquals(Map.of(), other);
    }

    /** One that is NOT_THREAD_SAFE says nothing of what its calls order: there the threads lock. */
    @ParameterizedTest
    @ValueSource(strings = {"computeIfAbsent", "updateAndGet", "addAll", "replaceAll", "run", "call"})
    void whatTheProgramsCodeMadeForTheLibrary(String way) {
        Map<String, String> other = new TreeMap<>();
        for (MemoryModel model : MemoryModel.values()) {
            for (Treatment library : List.of(Treatment.THREAD_SAFE, Treatment.NOT_THREAD_SAFE)) {
                boolean locked = library == Treatment.NOT_THREAD_SAFE;
                Set<String> inside = outcomes(model, Treatment.UNDER_TEST, "madeBy", way, locked);
                Set<String> outside = outcomes(model, library, "madeBy", way, locked);
                if (!outside.equals(inside)) {
                    other.put(model + " " + library, outside + ", not " + inside);
                }
            }
        }
        assertEquals(Map.of(), other);
    }

    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aValueTheProgramsOverrideMakes(MemoryModel model) {
        same("madeByAnOverride", model);
    }

    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void aValueTheProgramsFunctionMakes(MemoryModel model) {
        same("madeByAFunction", model);
    }

    private static void same(String program, MemoryModel model) {
        assertEquals(
                outcomes(model, Treatment.UNDER_TEST, program), outcomes(model, Treatment.THREAD_SAFE, program));
    }

    private static Set<String> outcomes(MemoryModel model, Treatment library, String program, Object... args) {
        SearchResult found = Scenario.of(Holders.Program.class, program, args)
                .treat(library, "examples.subset.Holders")
                .treat(Treatment.UNDER_TEST, "examples.subset.Holders$Program")
                .memoryModel(model)
                .search()
                .bound(2)
                .run();
        assertTrue(found.complete());
        return new TreeSet<>(found.outcomes().keySet());
    }
}
