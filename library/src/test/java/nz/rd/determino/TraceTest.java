package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A run's trace: what happened, as lines that a diff can compare. */
class TraceTest {
    static int balance;

    static void pay(int amount) {
        int had = balance;
        balance = had - amount;
    }

    static int twoPay() throws InterruptedException {
        balance = 100;
        Thread ann = new Thread(() -> pay(20), "Ann");
        ann.start();
        pay(30);
        ann.join();
        System.out.println("left  " + balance);
        return balance;
    }

    /** What this thread did at the program's own lines, without the inside of its calls into the JDK. */
    private static List<String> facts(Run run, String who) {
        return run.trace().lines().filter(l -> l.matches(who + " \\d+  .*  at TraceTest\\..*") && !l.contains("  in ")).toList();
    }

    @Test
    void eachLineIsAFact() {
        Run lost = Determino.run(TraceTest::twoPay, "main to the write of TraceTest.balance", "Ann to end");
        assertEquals("70", lost.outcome());
        List<String> ann = facts(lost, "Ann");
        assertTrue(ann.get(0).matches("Ann \\d+  read  TraceTest\\.balance = 100  at TraceTest\\.pay\\(TraceTest\\.java:\\d+\\)"), ann.toString());
        assertTrue(ann.get(1).matches("Ann \\d+  write  TraceTest\\.balance = 80  at .*"), ann.toString());
        assertEquals(2, ann.size());
        assertTrue(lost.trace().lines().anyMatch(l -> l.matches("Ann \\d+  end")), lost.trace());
        assertTrue(lost.trace().lines().anyMatch(l -> l.matches("main \\d+  output  \"left  70\\\\n\"  at TraceTest\\.twoPay\\(.*\\)  in PrintStream\\.println")), lost.trace());
        assertTrue(lost.trace().endsWith("\noutcome  70\n"));
        assertEquals(lost.trace(), lost.again().trace());
    }

    /** In another order the same step has the same name, so a diff shows what each thread did otherwise and not only that the numbers moved. */
    @Test
    void aStepKeepsItsNameInAnotherOrder() {
        Run lost = Determino.run(TraceTest::twoPay, "main to the write of TraceTest.balance", "Ann to end"), right = Determino.run(TraceTest::twoPay);
        assertEquals(facts(lost, "Ann").stream().map(l -> l.replaceAll(" = \\d+", "")).toList(), facts(right, "Ann").stream().map(l -> l.replaceAll(" = \\d+", "")).toList());
        TreeSet<String> differ = new TreeSet<>(facts(lost, "Ann"));
        differ.removeAll(facts(right, "Ann"));
        assertEquals(2, differ.size(), differ.toString()); // it read 100 where it reads 70 in the other, and wrote accordingly
    }

    @Test
    void theNameOfAStepLeadsToItsMoment() {
        Run lost = Determino.run(TraceTest::twoPay, "main to the write of TraceTest.balance", "Ann to end");
        String write = facts(lost, "Ann").get(1), name = write.substring(0, write.indexOf("  "));
        Moment m = lost.at(lost.step(name));
        assertEquals(100, m.world().field(TraceTest.class, "balance"));
        assertEquals(80, m.next().world().field(TraceTest.class, "balance"));
        assertThrows(IllegalArgumentException.class, () -> lost.step("Ann 999"));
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

    /** A store that waits lands as a fact of its own, done by the processor. */
    @Test
    void aStoreLandsLater() {
        Run run = Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2)).search(TraceTest::bothMiss, 3000).run("0,0");
        List<String> all = run.trace().lines().toList();
        String asked = all.stream().filter(l -> l.matches("Ann \\d+  write  TraceTest\\.x = 1  at .*")).findFirst().orElseThrow(() -> new AssertionError(run.trace()));
        String lands = all.stream().filter(l -> l.matches("the processor of Ann \\d+  lands  TraceTest\\.x = 1")).findFirst().orElseThrow(() -> new AssertionError(run.trace()));
        assertTrue(all.indexOf(asked) < all.indexOf(lands), run.trace());
    }

    @Test
    void fromTheCommandLine(@TempDir Path dir) throws Exception {
        Run run = Determino.run(TraceTest::twoPay);
        Path file = dir.resolve("a.run");
        run.save(file);
        assertEquals(run.trace().stripTrailing(), Main.answer("trace", file.toString()));
        String read = facts(run, "Ann").get(0), name = read.substring(0, read.indexOf("  "));
        assertTrue(Main.answer("show", file + "@" + name).startsWith("Before step " + run.step(name) + " of "));
        Files.delete(file);
    }
}
