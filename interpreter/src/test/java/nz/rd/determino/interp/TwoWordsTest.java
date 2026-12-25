package nz.rd.determino.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.interp.Platform.Arch;
import nz.rd.determino.interp.Platform.Tier;
import nz.rd.determino.interp.sched.Chooser;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 32-bit platforms (jit.TwoWords): a long or double is seen half written exactly where the table says its access is
 * two words, with the halves the table's order allows, and not found, every schedule, where it says whole. Each
 * search ends within 3,000 runs.
 *
 * <p>The programs (probe.w32): one thread writes, one reads. TornLong: a long field, the constant -1. TornLongComputed:
 * the same, the value not a constant. TornElement: a long[] element, not a constant. TornDouble, TornDoubleElement: a
 * double field and element, the constant 1.1. TornVolatile: a volatile long field.
 */
@Tag("slow")
class TwoWordsTest {
    private static final Set<String> WHOLE = Set.of("new", "old");
    /** The low word new and the high old; the high new and the low old. */
    private static final String LOW = "torn ffffffff", HIGH = "torn ffffffff00000000";
    private static final String DOUBLE_LOW = "torn 9999999a", DOUBLE_HIGH = "torn 3ff1999900000000";

    private static Set<String> found(Arch arch, Tier tier, String program) {
        Referee referee = new Referee(Platform.hotspot(arch, tier), PlainTest.SOURCE);
        // ARM32 C2 is searched by states seen: with the order of the two words a choice at each access, and what C2
        // knows a choice too, the search by sleep sets alone did not end within 6,000 runs.
        referee.states = arch == Arch.ARM32 && tier == Tier.C2;
        Referee.Search s = referee.search("probe.w32." + program, 3_000);
        System.out.println(program + " on " + arch + " " + tier + ": " + s.runs() + " runs, " + s.outcomes().keySet());
        assertTrue(s.exhaustive(), program + " on " + arch + " " + tier + ": the search reached its bound");
        return new TreeSet<>(s.outcomes().keySet());
    }

    private static Set<String> with(String... torn) {
        Set<String> all = new TreeSet<>(WHOLE);
        all.addAll(Set.of(torn));
        return all;
    }

    private static void check(Arch arch, Tier tier, String program, String... torn) {
        assertEquals(with(torn), found(arch, tier, program), program + " on " + arch + " " + tier);
    }

    /**
     * x86-32: stores reach memory in the order made, so the order of the words shows. Two words low then high against
     * a reader of low then high gives both halves; a constant stored high first (C1) gives only the high half new.
     */
    @Test
    void x86InterpreterMovesALongFieldWholeAndAnElementAsTwoWords() {
        check(Arch.X86_32, Tier.INTERPRETER, "TornLong");
        check(Arch.X86_32, Tier.INTERPRETER, "TornLongComputed");
        check(Arch.X86_32, Tier.INTERPRETER, "TornElement", LOW, HIGH);
        check(Arch.X86_32, Tier.INTERPRETER, "TornDouble");
        check(Arch.X86_32, Tier.INTERPRETER, "TornDoubleElement");
        check(Arch.X86_32, Tier.INTERPRETER, "TornVolatile");
    }

    @Test
    void x86C1StoresLowThenHighAndAConstantHighFirst() {
        check(Arch.X86_32, Tier.C1, "TornLong", HIGH);
        check(Arch.X86_32, Tier.C1, "TornLongComputed", LOW, HIGH);
        check(Arch.X86_32, Tier.C1, "TornElement", LOW, HIGH);
        // The one double that is two words anywhere on x86-32: C1's constant. Its reader reads whole.
        check(Arch.X86_32, Tier.C1, "TornDouble", DOUBLE_HIGH);
        check(Arch.X86_32, Tier.C1, "TornDoubleElement", DOUBLE_HIGH);
        check(Arch.X86_32, Tier.C1, "TornVolatile");
    }

    @Test
    void x86C2StoresLowThenHighConstantOrNot() {
        check(Arch.X86_32, Tier.C2, "TornLong", LOW, HIGH);
        check(Arch.X86_32, Tier.C2, "TornLongComputed", LOW, HIGH);
        check(Arch.X86_32, Tier.C2, "TornElement", LOW, HIGH);
        check(Arch.X86_32, Tier.C2, "TornDouble");
        check(Arch.X86_32, Tier.C2, "TornDoubleElement");
        check(Arch.X86_32, Tier.C2, "TornVolatile");
    }

    /**
     * ARM32: a plain long is two words in every tier, field or element. The processor's model lets two stores reach
     * memory in either order, so both halves are found whatever order the code has.
     */
    @Test
    void armPlainLongIsTwoWordsInEveryTier() {
        for (Tier tier : Tier.values()) {
            check(Arch.ARM32, tier, "TornLong", LOW, HIGH);
            check(Arch.ARM32, tier, "TornLongComputed", LOW, HIGH);
            check(Arch.ARM32, tier, "TornElement", LOW, HIGH);
            check(Arch.ARM32, tier, "TornVolatile");
            check(Arch.ARM32, tier, "TornDoubleElement");
        }
    }

    /** ARM32: a double is one instruction, but the interpreter's slow field path moves it as a long. */
    @Test
    void armDoubleIsWholeButInTheInterpretersFieldPath() {
        check(Arch.ARM32, Tier.INTERPRETER, "TornDouble", DOUBLE_LOW, DOUBLE_HIGH);
        check(Arch.ARM32, Tier.C1, "TornDouble");
        check(Arch.ARM32, Tier.C2, "TornDouble");
    }

    @Test
    void nothingIsTornOnSixtyFourBits() {
        for (Arch arch : new Arch[] {Arch.X86_64, Arch.AARCH64}) {
            for (String program : new String[] {"TornLong", "TornElement", "TornDouble"}) {
                check(arch, Tier.C2, program);
            }
        }
    }

    /** JDK 25 has no x86-32 port; ARM32 is in both; only HotSpot's 32-bit ports have a table. */
    @Test
    void platformsWithoutAPortAreRefusedByName() {
        Unmodelled none = assertThrows(Unmodelled.class, () -> new Platform(Arch.X86_32, Platform.Vm.HOTSPOT, Tier.C2, 25, Platform.Os.LINUX));
        assertTrue(none.getMessage().contains("X86_32") && none.getMessage().contains("25"), none.getMessage());
        Platform arm25 = new Platform(Arch.ARM32, Platform.Vm.HOTSPOT, Tier.C1, 25, Platform.Os.LINUX);
        assertEquals("ok", new Referee(arm25, PlainTest.SOURCE).run("probe.w32.TornLong", Chooser.FIRST).outcome().isEmpty() ? "" : "ok");
        Platform j9 = new Platform(Arch.ARM32, Platform.Vm.OPENJ9, Tier.C2, 21, Platform.Os.LINUX);
        Unmodelled noTable = assertThrows(Unmodelled.class, () -> new Referee(j9, PlainTest.SOURCE).run("probe.w32.TornLong", Chooser.FIRST));
        assertTrue(noTable.getMessage().contains("OPENJ9 on ARM32"), noTable.getMessage());
    }

    /** The rest of a 32-bit platform is its 64-bit table: store buffering on x86-32 as on x86-64. */
    @Test
    void theRestIsTheSixtyFourBitTable() {
        assertTrue(LitmusTest.outcomes(Platform.hotspot(Arch.X86_32, Tier.C2), "probe.SB").contains("0,0"));
        assertEquals(LitmusTest.outcomes(Platform.hotspot(Arch.X86_64, Tier.C2), "probe.MP"), LitmusTest.outcomes(Platform.hotspot(Arch.X86_32, Tier.C2), "probe.MP"));
    }

    /**
     * A long stored whole and read by the same thread as two words: the thread sees its own store, whole. (Found by a
     * JCTools queue losing elements on the weakest platform: a word and its variable were two places to the processor.)
     */
    @Test
    void aThreadSeesItsOwnWholeStoreThroughTwoWordReads() {
        for (Platform p : java.util.List.of(Platform.weakest(), Platform.hotspot(Arch.ARM32, Tier.C1), Platform.hotspot(Arch.X86_32, Tier.C2))) {
            Referee referee = new Referee(p, PlainTest.SOURCE);
            referee.states = true;
            Referee.Search s = referee.search("probe.w32.MixedWidth", 20_000);
            System.out.println("MixedWidth on " + p + ": " + s.runs() + " runs, " + s.outcomes().keySet());
            assertTrue(s.exhaustive());
            for (String outcome : s.outcomes().keySet()) {
                assertTrue(outcome.startsWith("100000002,"), "on " + p + ": " + outcome);
            }
        }
    }
}
