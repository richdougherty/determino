package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.spin.RuleSpins;
import examples.spin.StoreSpins;
import examples.spin.WaitShapes;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * The controls over spin detection: rules that say a loop is a spin or work ({@code spinLoop}, {@code workingLoop}),
 * turning detection off ({@code spinHeuristic(false)}), its limits ({@code loopDepthLimit}, {@code loopCarriedLimit}), and the report of a run that
 * stalls ({@link Outcome#stall()}).
 */
class LoopRulesTest {
    private static final String RULES = "examples.spin.RuleSpins";

    private static Scenario rule(String how) {
        return Scenario.of(RuleSpins.class, "run", how).stepLimit(100_000).strictStalls(); // Stalls as they are: not recovered.
    }

    private static SearchResult search(Scenario s) {
        return s.explore(2, Reduction.NEEDED_DEPARTURES, 1_000);
    }

    // ---- the report of a stalled run ----

    @Test
    void aStepLimitSaysWhichLoopWasGoingRoundAndWhy() {
        Outcome o = rule("hashing").stepLimit(5_000).run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        String stall = o.stall();
        assertNotNull(stall);
        assertTrue(stall.contains("thread \"main\" (t):"), stall);
        assertTrue(stall.contains("loop at RuleSpins.run:"), stall);
        assertTrue(stall.contains("working: its last turn changed something"), stall);
        assertTrue(stall.contains("RuleSpins.turns"), stall); // The write that made it work.
        assertTrue(stall.contains("at examples.spin.RuleSpins.run(RuleSpins.java:"), stall); // The thread's stack, in the program's terms,
        assertFalse(stall.contains("nz.rd.determino.internal") || stall.contains("nz.rd.determino.internal.engine"), stall); // not determino's.
        assertTrue(stall.contains("thread \"producer\" (t.0): not yet run"), stall);
        assertTrue(stall.contains("spinLoop(\"" + RULES + "#run[2]\")"), stall); // How to say it is a spin: its place, which lines don't move.
        assertTrue(stall.contains(RULES + "#run:" + hashingLine()), stall); // Its line too, for people.
        assertEquals("STEP_LIMIT ", o.label()); // Not part of the label: searches group by it.
        assertNull(rule("hashing").run(Oracle.usual()).stall()); // A run that finishes has none.
    }

    @Test
    void aReplayedStallHasItsReport() {
        // Under the fairness of a single run a step limit past 20,000 steps would be a preemption, not a stall.
        SearchResult r = search(rule("hashing").stepLimit(5_000));
        Outcome stalled = r.outcomes().get("STEP_LIMIT ");
        assertNotNull(stalled, r.outcomes().keySet().toString());
        assertNotNull(stalled.stall());
        Outcome replayed = rule("hashing").stepLimit(5_000).replay(stalled.schedule());
        assertEquals(Outcome.Kind.STEP_LIMIT, replayed.kind());
        assertTrue(replayed.stall().contains("loop at RuleSpins.run:"), replayed.stall());
    }

    @Test
    void aStallInsideTheJdkNamesTheJdkLoopsByTheirOwnNames() {
        // With detection off, the spin round ConcurrentLinkedQueue.poll is a step limit; its loops inside the JDK's
        // copy are named as the JDK's own.
        Outcome o = rule("clqPoll").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).spinHeuristic(false).memoryModel(MemoryModel.SEQUENTIAL).stepLimit(5_000).run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        assertTrue(o.stall().contains(RULES + "#run:"), o.stall());
        assertTrue(o.stall().contains("java.util.concurrent.ConcurrentLinkedQueue#"), o.stall());
        assertFalse(o.stall().contains("determino.surrogate"), o.stall());
    }

    // ---- rules ----

    @Test
    void aSpinRuleMakesAWaitDetectionTakesForWorkStandAside() {
        Outcome before = rule("hashing").run(Oracle.usual());
        assertTrue(before.steps() > 20_000, before.steps() + " steps"); // Preempted only by fairness.
        assertEquals(Set.of("STEP_LIMIT ", "x"), search(rule("hashing")).outcomes().keySet());
        for (String loop : new String[] {RULES + "#run", RULES + "#*", RULES + "#run:" + hashingLine(), RULES + "#run[2]", "examples.spin.*"}) {
            Scenario s = rule("hashing").spinLoop(loop);
            Outcome o = s.run(Oracle.usual());
            assertEquals("x", o.label(), loop);
            assertTrue(o.steps() < 1_000, loop + ": " + o.steps() + " steps");
            SearchResult r = search(s);
            assertEquals(Set.of("x"), r.outcomes().keySet(), loop);
            assertTrue(r.complete(), loop);
        }
    }

    /** The line of the loop head of {@code counting}, as a step-limited run's report names it. */
    private static int hashingLine() {
        String stall = rule("hashing").stepLimit(5_000).run(Oracle.usual()).stall();
        int at = stall.indexOf(RULES + "#run:") + (RULES + "#run:").length();
        int end = at;
        while (Character.isDigit(stall.charAt(end))) {
            end++;
        }
        return Integer.parseInt(stall.substring(at, end));
    }

    @Test
    void aRuleForAnotherLineOrMethodChangesNothing() {
        Outcome o = rule("hashing").spinLoop(RULES + "#run:1").spinLoop(RULES + "#progress").spinLoop(RULES + "#run[1]")
                .spinLoop(RULES + "#run[3]").spinLoop("examples.*").spinLoop("examples.spin.corpus.*").run(Oracle.usual());
        assertTrue(o.steps() > 20_000, o.steps() + " steps");
    }

    @Test
    void aWorkingRuleMakesASpinWork() {
        Scenario s = Scenario.of(StoreSpins.class, "run", "doWhile").stepLimit(20_000).strictStalls().workingLoop("examples.spin.StoreSpins#run");
        Outcome o = s.run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind()); // Never stands aside: the producer never runs.
        assertTrue(o.stall().contains("a rule says it works"), o.stall());
        assertEquals("x", Scenario.of(StoreSpins.class, "run", "doWhile").stepLimit(20_000).run(Oracle.usual()).label());
    }

    @Test
    void theClosestRuleWins() {
        Scenario spinClass = rule("hashing").spinLoop(RULES + "#*");
        assertEquals("x", spinClass.run(Oracle.usual()).label());
        assertTrue(spinClass.workingLoop(RULES + "#run").run(Oracle.usual()).steps() > 20_000);
        assertEquals("x", rule("hashing").workingLoop(RULES + "#*").spinLoop(RULES + "#run").run(Oracle.usual()).label());
    }

    /** No rule decides a tie (it was work, silently): one scope given both is refused at once. */
    @Test
    void aSpinAndAWorkingRuleOnOneScopeAreRefused() {
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> rule("hashing").spinLoop(RULES + "#run").workingLoop(RULES + "#run"));
        assertEquals(RULES + "#run is both a spin and a working loop: give one", e.getMessage());
    }

    /** A line's rule and an index's name one loop as closely, which only the run finds: it ends there, naming both. */
    @Test
    void aLineAndAnIndexRuleOnOneLoopAreRefused() {
        Outcome o = rule("hashing").spinLoop(RULES + "#run:" + hashingLine()).workingLoop(RULES + "#run[2]").run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.toString());
        assertTrue(o.detail().startsWith("the loop at RuleSpins.run:" + hashingLine() + " is named as closely by spinLoop("
                + RULES + "#run:" + hashingLine() + ") and workingLoop(" + RULES + "#run[2]), a spin and a working loop"), o.detail());
        assertEquals("x", rule("hashing").spinLoop(RULES + "#run:" + hashingLine()).spinLoop(RULES + "#run[2]").run(Oracle.usual()).label(),
                "two rules that agree");
    }

    @Test
    void rulesAreChecked() {
        for (String bad : new String[] {"Foo", "#run", "Foo#", "Foo#run:", "Foo#run:x", "Foo#*:3", "Foo#run[0]", "Foo#run[x]", "Foo#run[1",
                "Foo#*[1]", "Foo#run:3[1]", ".*", "*", "a..*", "a.*.*", "Foo#[1]"}) {
            assertThrows(IllegalArgumentException.class, () -> rule("plain").spinLoop(bad), bad);
            assertThrows(IllegalArgumentException.class, () -> rule("plain").workingLoop(bad), bad);
            assertThrows(IllegalArgumentException.class, () -> rule("plain").aggressiveSpins(bad), bad);
        }
        for (String good : new String[] {"a.Foo#run[1]", "a.Foo#run:3", "a.Foo#run", "a.Foo#*", "a.*", "a.b.*", "Foo#run[12]"}) {
            rule("plain").spinLoop(good).aggressiveSpins(good);
            rule("plain").workingLoop(good).aggressiveSpins(good);
        }
    }

    @Test
    void withDetectionOffOnlyHintedLoopsStandAside() {
        Scenario plain = rule("plain").spinHeuristic(false);
        assertTrue(plain.run(Oracle.usual()).steps() > 20_000);
        assertEquals("x", plain.spinLoop(RULES + "#run").run(Oracle.usual()).label());
        assertTrue(plain.spinLoop(RULES + "#run").run(Oracle.usual()).steps() < 1_000);
        SearchResult yields = search(Scenario.of(WaitShapes.class, "run", "yield").stepLimit(100_000).spinHeuristic(false));
        assertEquals(Set.of("x"), yields.outcomes().keySet());
        assertTrue(yields.complete());
    }

    // ---- limits ----

    @Test
    void loopLimitsAreChecked() {
        assertThrows(IllegalArgumentException.class, () -> rule("plain").loopDepthLimit(0));
        assertThrows(IllegalArgumentException.class, () -> rule("plain").loopCarriedLimit(-1));
    }

    /** Past either limit a loop that gets somewhere is never taken for a spin: no time passes. */
    @Test
    void pastTheLimitsNoLoopThatGetsSomewhereStandsAside() {
        String[][] cases = {{"secondCarriedMoves", "3000"}, {"deep", "48"}, {"deepNoLocals", "48"}};
        int[][] limits = {{4, 256}, {1, 256}, {2, 1}, {4, 1}, {4, 0}, {1, 0}};
        for (String[] c : cases) {
            for (int[] l : limits) {
                for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64}) {
                    Outcome o = Scenario.of(RuleSpins.class, "progress", c[0]).memoryModel(model).loopDepthLimit(l[0]).loopCarriedLimit(l[1]).stepLimit(100_000)
                            .run(Oracle.usual());
                    String what = c[0] + " " + l[0] + "/" + l[1] + " " + model;
                    assertEquals(c[1], o.label(), what);
                    assertEquals(0, o.virtualNanos(), what + ": time passed, so a loop stood aside");
                }
            }
        }
    }

    /**
     * Past the limits a spin may no longer be found: at worst a stall, reported. A spin round a call with a loop of
     * its own inside needs two loops followed; carried values need room to be compared.
     */
    @Test
    void pastTheLimitsASpinMayStallButIsReported() {
        Scenario nested = Scenario.of(StoreSpins.class, "run", "tryTake").stepLimit(5_000).strictStalls();
        assertEquals("x", nested.run(Oracle.usual()).label());
        Outcome shallow = nested.loopDepthLimit(1).run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, shallow.kind());
        assertTrue(shallow.stall().contains("StoreSpins.tryTake"), shallow.stall());
        Scenario carrying = Scenario.of(WaitShapes.class, "run", "carriedConstant").stepLimit(5_000).strictStalls();
        assertEquals("x", carrying.run(Oracle.usual()).label());
        Outcome full = carrying.loopCarriedLimit(1).run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, full.kind());
        assertTrue(full.stall().contains("more values than are compared"), full.stall());
    }
}
