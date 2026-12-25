package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The world at a moment as text, and what differs between two. */
class SnapshotTest {
    static class Till {
        int balance = 100;
        Till next;

        synchronized void pay(int amount) {
            int left = balance - amount;
            balance = left;
        }
    }

    static Till till;

    static int pays() throws InterruptedException {
        till = new Till();
        Thread ann = new Thread(() -> till.pay(20), "Ann");
        ann.start();
        ann.join();
        return till.balance;
    }

    /** Not a static field of this class itself: the program inside begins by initializing the class, and would make a run of its own. */
    static class Its {
        static final Run PAYS = Determino.run(SnapshotTest::pays);
    }

    /** The moment before the step of Ann's that these words are in. */
    private static Moment before(Run run, String words) {
        return run.at(run.path().stream().filter(s -> s.who().equals("Ann") && s.toString().contains(words)).findFirst().orElseThrow().number());
    }

    @Test
    void whatAReaderOfTheProgramKnows() {
        List<String> lines = before(Its.PAYS, ".balance = 80").snapshot().lines();
        String it = lines.stream().filter(l -> l.startsWith("SnapshotTest.till = ")).findFirst().orElseThrow().substring("SnapshotTest.till = ".length());
        assertTrue(it.matches("SnapshotTest\\$Till@\\w+"), it);
        assertTrue(lines.containsAll(List.of(
                it + ".balance = 100",
                it + ".next = null",
                "the lock of " + it + " = held by Ann",
                "Ann, SnapshotTest$Till.pay: this = " + it,
                "Ann, SnapshotTest$Till.pay: amount = 20",
                "Ann, SnapshotTest$Till.pay: left = 80",
                "main, SnapshotTest.pays: ann = Thread \"Ann\"",
                "printed = \"\"")), String.join("\n", lines));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("Ann = at SnapshotTest$Till.pay(")), String.join("\n", lines));
    }

    @Test
    void whatOneStepChanged() {
        Moment write = before(Its.PAYS, ".balance = 80");
        List<String> changed = write.next().snapshot().since(write.snapshot());
        assertEquals(2, changed.size(), changed.toString()); // where Ann is, and the write
        assertTrue(changed.get(0).startsWith("Ann: at SnapshotTest$Till.pay("), changed.toString());
        assertTrue(changed.get(1).matches("SnapshotTest\\$Till@\\w+\\.balance: 100 -> 80"), changed.toString());
    }

    @Test
    void oneMomentHasOneSnapshot() {
        Moment m = before(Its.PAYS, ".balance = 80");
        assertEquals(m.snapshot(), m.snapshot());
        assertEquals(m.snapshot().text(), Its.PAYS.again().at(m.step()).snapshot().text());
        assertEquals(List.of(), m.snapshot().since(m.snapshot()));
        assertNotEquals(m.snapshot(), m.next().snapshot());
    }

    /** Every kind of value, as the program would write it. */
    static class Kinds {
        boolean yes = true;
        char c = 'x';
        byte b = -2;
        long l = 5_000_000_000L;
        float f = 1.5f;
        double d = -0.25;
        String s = "a\nb \u20ac";
        Object boxed = 7;
        boolean[] flags = {false, true};
        long[] longs = {5_000_000_000L};
        float[] floats = {1.5f};
        double[] doubles = {-0.25};
        char[] chars = {'x'};
        byte[] bytes = {1, -1};
        int[] many = new int[1000];
        Object[] objects = {"s", null};
        List<Object> list = new ArrayList<>(List.of("in the list"));
    }

    static Kinds kinds;

    static int everyKind() {
        kinds = new Kinds();
        kinds.many[500] = 9;
        return 0;
    }

    @Test
    void everyKindOfValue() {
        Run run = Determino.run(SnapshotTest::everyKind);
        String text = run.at(run.steps()).snapshot().text().replaceAll("@\\w+", "");
        for (String line : List.of("yes = true", "c = 'x'", "b = -2", "l = 5000000000", "f = 1.5", "d = -0.25", "s = \"a\\nb \u20ac\"", "boxed = 7")) {
            assertTrue(text.contains("\nSnapshotTest$Kinds." + line + "\n"), line + " in\n" + text);
        }
        for (String line : List.of("boolean[][0] = false", "boolean[][1] = true", "long[][0] = 5000000000", "float[][0] = 1.5", "double[][0] = -0.25", "char[][0] = 'x'",
                "byte[] in hex = 01ff", "int[].length = 1000", "int[][500] = 9", "Object[][0] = \"s\"", "Object[][1] = null", "Object[][0] = \"in the list\"")) {
            assertTrue(text.contains("\n" + line + "\n"), line + " in\n" + text);
        }
        assertFalse(text.contains("int[][499]"), text); // of a long array, only what isn't as it was made
    }

    static int x, y, a, b;

    static String bothMiss() throws InterruptedException {
        x = y = 0;
        Thread ann = new Thread(() -> {
            x = 1;
            a = y;
        }, "Ann");
        ann.start();
        y = 1;
        b = x;
        ann.join();
        return a + "," + b;
    }

    /** What a thread has written and memory hasn't got yet. */
    @Test
    void aStoreOnItsWay() {
        Run run = Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)).run(SnapshotTest::bothMiss, "Ann to the write of SnapshotTest.x", "Ann 1");
        List<String> lines = before(run, "SnapshotTest.x").next().snapshot().lines();
        assertTrue(lines.contains("SnapshotTest.x = 0"), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.matches("Ann's store to SnapshotTest\\.x, not finished \\(\\d+\\) = 1")), lines.toString());
    }

    @Test
    void fromTheCommandLine(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("a.run");
        Its.PAYS.save(file);
        Moment write = before(Its.PAYS, ".balance = 80");
        assertEquals(write.snapshot().text().stripTrailing(), Main.answer("snapshot", file + "@" + write.step()));
        assertEquals(String.join("\n", Its.PAYS.at(Its.PAYS.steps()).snapshot().since(write.snapshot())), Main.answer("snapshot", file + "@" + write.step(), "end"));
    }
}
