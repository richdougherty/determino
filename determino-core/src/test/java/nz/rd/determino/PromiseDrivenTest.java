package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.promise.Scenarios;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * Hand-driven interleavings of the toy Scala promise, each one exact schedule, checked to have happened. The first
 * three races are in {@link ScriptTest}.
 */
class PromiseDrivenTest {
    private static String run(Script script, Object... args) {
        Outcome o = Scenario.of(Scenarios.class, (String) args[0], java.util.Arrays.copyOfRange(args, 1, args.length)).run(script);
        script.assertFinished();
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.detail() + " " + script.log());
        return o.label();
    }

    @Test
    void callbacksAddedBeforeLinkingMoveToTheRoot() {
        java.util.function.Supplier<Script> script = () -> new Script().runToEnd("adder").runToEnd("worker-0").runToEnd("completer");
        assertEquals("inner=Success[value=7]x1 outer=Success[value=7]x1 innerState=Link outer=Success[value=7]",
                run(script.get(), "drivenLinking", "NONE"));
        assertEquals("outer=Success[value=7]x1 innerState=Link outer=Success[value=7]",
                run(script.get(), "drivenLinking", "LINK_DROPS_CALLBACKS"));
    }

    // ---- the linking machinery's own races, on a chain A -> B -> C ----

    private static Script.Condition compressing() {
        return Script.at("DefaultPromise$Link.compressed").and(Script.about("AtomicReference.compareAndSet"));
    }

    @Test
    void twoCompressionsRace() {
        Script script = new Script().runUntil("r1", compressing()).runToEnd("r2").runToEnd("r1").runToEnd("completer");
        assertEquals("r1=Success[value=7]x1 r2=Success[value=7]x1 A=Link->C B=Link->C C=Try",
                run(script, "drivenChain", "NONE", "callbacks"));
    }

    @Test
    void completionDuringCompressionUnlinks() {
        Script script = new Script().runUntil("r1", compressing()).runToEnd("completer").runToEnd("r1").runToEnd("r2");
        assertEquals("r1=Success[value=7]x1 r2=Success[value=7]x1 A=Try B=Link->C C=Try",
                run(script, "drivenChain", "NONE", "callbacks"));
    }

    @Test
    void theRootMovesDuringCompression() {
        Script script = new Script().runUntil("r1", compressing()).runToEnd("relinker").runToEnd("worker-0").runToEnd("r1")
                .runToEnd("completer");
        assertEquals("d=Success[value=7]x1 r1=Success[value=7]x1 A=Link->D B=Link->C C=Link->D D=Try",
                run(script, "drivenChain", "NONE", "relink"));
    }

    private static Script completerCompressesAsTheRootMoves() {
        return new Script().runUntil("completer", compressing()).runToEnd("relinker").runToEnd("worker-0").runToEnd("completer")
                .runToEnd("r1");
    }

    @Test
    void completingThroughAStaleRoot() {
        assertEquals("d=Success[value=7]x1 r1=Success[value=7]x1 A=Try B=Link->C C=Try D=Try",
                run(completerCompressesAsTheRootMoves(), "drivenChain", "NONE", "relink"));
        assertEquals("r1=Success[value=7]x1 A=Try B=Link->C C=Try D=Callbacks",
                run(completerCompressesAsTheRootMoves(), "drivenChain", "TRUST_ROOT", "relink"));
    }

    @Test
    void twoThreadsUnlinkTheSameChain() {
        Script script = new Script().runUntil("v1", Script.at("DefaultPromise.unlink").and(Script.about("AtomicReference.compareAndSet")))
                .runToEnd("v2").runToEnd("v1");
        assertEquals("v1=Success[value=7]x1 v2=Success[value=7]x1 A=Try B=Link->C C=Try",
                run(script, "drivenChain", "NONE", "values"));
    }
}
