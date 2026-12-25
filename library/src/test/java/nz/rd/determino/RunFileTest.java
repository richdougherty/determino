package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class RunFileTest {
    static final Setup ARM = Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2));

    @Test
    void aRunComesBackFromItsTextAndFromItsLine() {
        Run stale = ARM.search(ToyExamplesTest::publishPlainly, 20_000).run("0");
        assertEquals("0", Determino.again(ToyExamplesTest::publishPlainly, stale.text()).outcome());
        assertEquals("0", Determino.again(ToyExamplesTest::publishPlainly, stale.line()).outcome());
        System.out.println(stale.text() + stale.line().length() + " characters in its line");
    }

    @Test
    void aRunThatNoLongerFitsSaysWhatHasChanged() {
        String text = Determino.search(MomentTest::twoAdds, 1000).run("1").text();
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Determino.again(MomentTest::withoutALock, text));
        assertTrue(e.getMessage().contains("it is a run of nz/rd/determino/MomentTest#twoAdds"), e.getMessage());
        String other = text.replaceFirst("class \\p{XDigit}+", "class 00").replaceFirst("outcome 1", "outcome 3");
        e = assertThrows(IllegalStateException.class, () -> Determino.again(MomentTest::twoAdds, other));
        assertTrue(e.getMessage().contains("is another version"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Determino.again(MomentTest::twoAdds, text + "answer 5\n"));
    }

    @Test
    void aFailedRuleGivesALineThatMakesTheRunAgain() {
        String m = assertThrows(AssertionError.class, () -> Determino.search(MomentTest::twoAdds, 1000).assertAlways(o -> o.equals("2"))).getMessage();
        String line = m.substring(m.lastIndexOf("run1:"), m.lastIndexOf('"'));
        assertEquals("1", Determino.again(MomentTest::twoAdds, line).outcome());
    }

    @Test
    void theCommandLineRunsShowsAndForks(@TempDir Path dir) throws Exception {
        String file = dir.resolve("lost.run").toString();
        String program = "nz.rd.determino.MomentTest#twoAdds";
        assertTrue(Main.answer("search", program, "1000", "--find", "1", "-o", file).contains("-> 1"));
        assertTrue(Main.answer("search", program).contains("   1\n"));
        assertEquals("no static method nix() in " + RunFileTest.class.getName(), assertThrows(IllegalArgumentException.class, () -> Main.answer("run", RunFileTest.class.getName() + "#nix")).getMessage());
        assertTrue(Main.answer("show", file).endsWith("-> 1"));
        String at = Main.answer("show", file + "@4");
        System.out.println(at);
        assertTrue(at.contains("other reads MomentTest.count") || at.contains("other: reads MomentTest.count"), at);
        assertTrue(Main.answer("fork", file + "@4", "0").contains("-> 2"));
        assertThrows(IllegalArgumentException.class, () -> Main.answer("show"));
    }

    @Test
    void theProgramsClassesMayBeInAJar(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("a jar.jar");
        try (java.util.jar.JarOutputStream out = new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.zip.ZipEntry("nz/rd/determino/MomentTest.class"));
            out.write(MomentTest.class.getResourceAsStream("MomentTest.class").readAllBytes());
        }
        assertTrue(Main.answer("run", "nz.rd.determino.MomentTest#twoAdds", "-cp", jar.toString()).endsWith("-> 2"));
    }

    static int amount;
    static volatile int shown;

    static String saysNothingOfIt(int of) throws InterruptedException {
        amount = of;
        Thread other = new Thread(() -> shown = amount, "other");
        other.start();
        int seen = shown;
        other.join();
        return "done";
    }

    /** The same choices and the same outcome, and yet another run: only its steps tell. */
    @Test
    void aStepThatIsAnotherOneStopsTheRun() {
        Run run = Determino.run(sayingNothingOf(3));
        assertEquals("done", Determino.again(sayingNothingOf(3), run.text()).outcome());
        String was = run.text().replace("argument Integer 3", "argument Integer 4");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> Determino.again(sayingNothingOf(4), was));
        assertTrue(e.getMessage().contains("is not the one that was written down") && e.getMessage().contains("RunFileTest.amount=4"), e.getMessage());
        // Without digits to compare with, it goes unnoticed.
        String without = was.replace("\nseen " + Seen.VERSION + " ", "\nseen 0 ").replaceAll("\nstates \\w+ ", "\nstates another ");
        assertEquals("done", Determino.again(sayingNothingOf(4), without).outcome());
        String by = was.replaceAll("\nstates \\w+ ", "\nstates another ");
        assertTrue(assertThrows(IllegalStateException.class, () -> Determino.again(sayingNothingOf(4), by)).getMessage().contains("another build of the interpreter"));
    }

    static Program sayingNothingOf(int amount) {
        return () -> saysNothingOfIt(amount);
    }

    /** Written down and read back, every outcome found is made again with the same steps: with stores finishing late, and after a power failure. */
    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "the program's java.nio.file isn't modelled on Windows yet")
    void whatASearchFindsIsReadBack() {
        int read = 0;
        for (Setup on : new Setup[] {ARM, Determino.on(Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C1)), Determino.on(Platform.sequential()).with("crash,timeouts")}) {
            for (Program p : new Program[] {ToyExamplesTest::twoCustomersPay, ToyExamplesTest::savedWithSyncOfTheDirectoryToo, ToyExamplesTest::locksInTwoOrders, ToyExamplesTest::givesUpAfterAMinute}) {
                Search s = on.search(p, 300);
                for (String o : s.outcomes()) {
                    Run run = s.run(o);
                    assertEquals(run.path(), Determino.again(p, run.line()).path());
                    read++;
                }
            }
        }
        assertTrue(read > 20, read + " outcomes");
    }

    static class Hidden {
        int amount;
    }

    static Hidden hidden;

    static Program hiding(int amount) {
        return () -> {
            hidden = new Hidden();
            hidden.amount = amount;
            return saysNothingOfIt(1);
        };
    }

    /** What no step touches and no static field shows: the world's own digest sees it. */
    @Test
    void aWorldThatIsAnotherOneStopsTheRun() {
        String was = Determino.run(hiding(3)).text().replace("argument Integer 3", "argument Integer 4");
        String e = assertThrows(IllegalStateException.class, () -> Determino.again(hiding(4), was)).getMessage();
        assertTrue(e.startsWith("the world before step 0 is not") && e.contains("look the same"), e);
    }

    @Test
    void fieldsOnTheCommandLine(@TempDir Path dir) throws Exception {
        String file = dir.resolve("till.run").toString();
        Determino.on(Platform.sequential()).by(Orders.depthFirst()).search(ToyExamplesTest::twoCustomersPay, 300).run("Ann true, Bob true, left -60").save(Path.of(file));
        String changes = Main.answer("show", file, "ToyExamplesTest.balance");
        assertTrue(changes.contains("-> 20") && changes.endsWith("-> -60"), changes);
        assertEquals("ToyExamplesTest.balance = 100", Main.answer("show", file + "@8", "ToyExamplesTest.balance"));
        assertTrue(Main.answer("fork", file + "@8", "--script", "Bob to end", "--put", "ToyExamplesTest.balance=50").contains("Bob false"));
        assertThrows(IllegalArgumentException.class, () -> Main.answer("show", file + "@8", "Nobody.balance"));
        assertThrows(IllegalArgumentException.class, () -> Main.answer("fork", file + "@8", "0", "--put", "ToyExamplesTest.balance=many"));
    }

    static int counted;

    static int manyRounds() throws InterruptedException {
        Thread other = new Thread(() -> {
            for (int i = 0; i < 1500; i++) {
                counted++;
            }
        }, "other");
        other.start();
        for (int i = 0; i < 1500; i++) {
            counted++;
        }
        other.join();
        return counted;
    }

    /** A failure on a long run is still one that a person can read and copy from. */
    @Test
    void aLongRunIsToldByItsEndAndKeptInAFile() throws Exception {
        Search s = Determino.search(RunFileTest::manyRounds, 5);
        String e = assertThrows(AssertionError.class, () -> s.assertAlwaysWithinBound(o -> false)).getMessage();
        assertTrue(e.lines().count() < 300 && e.length() < 30_000, e.length() + " characters");
        java.util.regex.Matcher file = java.util.regex.Pattern.compile("Files.readString\\(Path.of\\(\"(.+?)\"").matcher(e);
        assertTrue(file.find(), e);
        Path kept = Path.of(file.group(1));
        assertTrue(e.contains(Determino.again(RunFileTest::manyRounds, java.nio.file.Files.readString(kept)).outcome()), e);
        java.nio.file.Files.delete(kept);
    }
}
