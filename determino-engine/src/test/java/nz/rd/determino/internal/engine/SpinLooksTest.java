package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A loop that waits, and looks at more on the way round than is kept: a change to any of it wakes the thread. */
class SpinLooksTest {
    /**
     * Past 32 targets, a turn of a loop counts as looking at anything. A step of two targets that took the count from 31
     * to 33 passed that over, and what was looked at after it was forgotten: the thread stood aside, and a change to what
     * it waited for didn't wake it. It went on at the spinners' turn, when no other thread could, and a search took the
     * change for one that didn't matter to it (368 runs of a small program, where 30 targets made 605 and 32 made 629).
     */
    @ParameterizedTest
    @ValueSource(ints = {5, 29, 30, 31, 32, 33, 34})
    void aLoopThatLooksAtManyThingsIsWokenByAChangeToTheLast(int before) {
        boolean[] set = new boolean[1], seen = new boolean[1];
        List<String> stepped = new ArrayList<>();
        Engine.Listener who = agent -> stepped.add(agent.id());
        Outcome o = Engine.run(
                main -> {
                    main.spawn("setter", setter -> {
                        setter.step(Op.change("set", "flag"));
                        set[0] = true;
                        setter.await(() -> Op.use("wait until", "seen"), () -> seen[0], Engine.NEVER);
                    });
                    while (!set[0]) {
                        main.loop("wait");
                        for (int i = 0; i < before; i++) {
                            main.step(Op.use("look", "one " + i));
                        }
                        main.step(Op.use("look", "two").using("at once"));
                        main.step(Op.use("look", "flag"));
                    }
                    main.step(Op.change("say", "seen"));
                    seen[0] = true;
                },
                new Config(Oracle.usual()).listening(who));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals(0, stepped.stream().filter(SpinTurn.ID::equals).count(), "the spinners' turns: " + stepped);
    }

    /**
     * Two turns that differ only in what they looked at past what is kept aren't the same: the loop goes on to other
     * things (slots of a long queue), and waits for nothing. Such a loop was taken for one that waits.
     */
    @ParameterizedTest
    @ValueSource(ints = {5, 31, 32, 33, 60})
    void aLoopThatLooksAtSomethingElseEachTurnIsNotWaiting(int before) {
        List<String> stepped = new ArrayList<>();
        Outcome o = Engine.run(
                main -> {
                    for (int turn = 0; turn < 5; turn++) {
                        for (int i = 0; i < before; i++) {
                            main.step(Op.use("look", "one " + i));
                        }
                        main.step(Op.use("look", "slot " + turn));
                        main.loop("scan");
                    }
                },
                new Config(Oracle.usual()).listening(agent -> stepped.add(agent.id())));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        assertEquals(0, stepped.stream().filter(SpinTurn.ID::equals).count(), "the spinners' turns: " + stepped);
    }

    /** One that looks at the same things each turn, however many, does wait. */
    @ParameterizedTest
    @ValueSource(ints = {5, 31, 32, 33, 60})
    void aLoopThatLooksAtTheSameEachTurnIs(int looks) {
        List<String> stepped = new ArrayList<>();
        Engine.run(
                main -> {
                    for (int turn = 0; turn < 5; turn++) {
                        for (int i = 0; i < looks; i++) {
                            main.step(Op.use("look", "one " + i));
                        }
                        main.loop("scan");
                    }
                },
                new Config(Oracle.usual()).listening(agent -> stepped.add(agent.id())));
        assertTrue(stepped.contains(SpinTurn.ID), "the steps: " + stepped);
    }

    /**
     * A loop that a rule says spins, and that calls a method with a loop of its own which was called once before. By the
     * order in which they came round, the called method's loop seemed to be the outer one, each turn of it to enter the
     * spin anew, and the thread never stood aside.
     */
    @Test
    void aSpinIsNotInsideTheLoopOfAMethodItCalls() {
        boolean[] set = new boolean[1];
        Outcome o = Engine.run(
                main -> {
                    main.spawn("setter", setter -> {
                        setter.step(Op.change("set", "flag"));
                        set[0] = true;
                    });
                    Runnable helps = () -> {
                        main.step(Op.change("count", "mine"));
                        main.loop("Helper#helps[1]");
                    };
                    helps.run();
                    while (!set[0]) {
                        main.step(Op.use("look", "flag"));
                        helps.run();
                        main.spin("Waiter#waits[1]");
                    }
                },
                new Config(Oracle.usual()).stepLimit(2_000));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
    }
}
