package nz.rd.determino.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** {@link Race#parse}: a race file, and what it says about one that isn't. */
@Tag("reproducer")
class RaceParseTest {
    private static String error(String text) {
        return assertThrows(IllegalArgumentException.class, () -> Race.parse(text)).getMessage();
    }

    @Test
    void readsTheNameAndEvents() {
        Race r = Race.parse("""
                race lost-update   # comment
                A read  examples.RacyCounter.count
                B write examples.RacyCounter.count @ RacyCounter.lambda$main$0:10
                """);
        assertEquals("lost-update", r.name());
        assertEquals(new Race.Event("A", Race.Kind.READ, "examples.RacyCounter", "count", null), r.events().get(0));
        assertEquals("RacyCounter.lambda$main$0:10", r.events().get(1).where());
    }

    @Test
    void namesTheLineOfAMistake() {
        assertEquals("line 2: a race line is 'race NAME': race", error("# a race\nrace\n"));
        assertEquals("line 1: the kind 'reads' is none of read, write, call: A reads x.Y.z", error("A reads x.Y.z"));
        assertEquals("line 3: 'count' isn't Owner.member (a binary class name, a dot, a field or method): B write count",
                error("race r\nA read x.Y.count\nB write count"));
        assertEquals("line 1: 'Y.' isn't Owner.member (a binary class name, a dot, a field or method): A read Y.", error("A read Y."));
        assertEquals("line 1: 'main' isn't Class.method or Class.method:line (simple class name): A read x.Y.z @ main",
                error("A read x.Y.z @ main"));
        assertEquals("line 1: not an event (ROLE KIND Owner.member [@ Class.method[:line]]): A read", error("A read"));
    }

    @Test
    void anIntsBitsOfEventsAtMost() {
        StringBuilder text = new StringBuilder("race many\n");
        for (int i = 0; i < Race.MAX_EVENTS; i++) {
            text.append("A read x.Y.f").append(i).append('\n');
        }
        assertEquals(Race.MAX_EVENTS, Race.parse(text.toString()).events().size());
        text.append("B read x.Y.g\n");
        assertEquals("line " + (Race.MAX_EVENTS + 2) + ": a race has at most 32 events: B read x.Y.g", error(text.toString()));
    }

    @Test
    void aRaceOfNoEventsIsRefused() {
        assertEquals("no events: a race with nothing to order would count as run", error("race nothing\n# A read x.Y.f\n"));
    }

    /** Another class's static field of the same name was the event too. An object goes by its own class's name. */
    @Test
    void aStaticFieldIsItsClasss() {
        Race.Event e = Race.parse("A read x.Counter.count").events().get(0);
        assertEquals(java.util.List.of(true, true, false, false), java.util.stream.Stream
                .of("Counter.count", "SubCounter@t.0#1.count", "Other.count", "Counter.counts")
                .map(target -> e.matches(nz.rd.determino.internal.engine.Op.use("read", target))).toList());
    }

    /** Steering that stops says so, also when the program interrupts the thread that waits. */
    @Test
    void anInterruptedWaitSaysItGaveUp() throws Exception {
        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(said, true));
        try {
            Gate.start(Race.parse("A read x.Y.f\nB read x.Y.f"));
            Thread first = new Thread(() -> {
                Gate.before(0b01); // Is A, at its event, and doesn't say that it happened.
            });
            first.start();
            first.join();
            Thread second = new Thread(() -> {
                Thread.currentThread().interrupt();
                Gate.before(0b10);
            }, "second");
            second.start();
            second.join();
        } finally {
            System.setErr(err);
        }
        assertEquals("[race] given up: B (second) was interrupted as it waited to B read x.Y.f", said.toString().trim());
    }
}
