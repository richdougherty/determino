package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class LogTest {
    static int n;

    static String twoAdd() throws InterruptedException {
        n = 0;
        Thread ann = new Thread(() -> n++, "Ann");
        ann.start();
        n++;
        ann.join();
        return "" + n;
    }

    /** One who didn't ask has one line, once it takes long, and a search is the same with it. */
    @Test
    void aSearchThatTakesLongSaysSoOnce() {
        long patience = Log.patience;
        PrintStream before = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setErr(new PrintStream(said));
        try {
            Determino.search(LogTest::twoAdd, 1000);
            assertEquals("", said.toString());
            Log.patience = 0;
            Determino.search(LogTest::twoAdd, 1000);
        } finally {
            Log.patience = patience;
            System.setErr(before);
        }
        assertTrue(said.toString().lines().count() == 1 && said.toString().contains("s  still searching LogTest::twoAdd: 0 runs so far of at most 1,000 runs, 0 outcomes (-Ddetermino.log=true says more, false nothing)"), said.toString());
    }

    private static String err(String on, Supplier<Object> work, Object[] gave) {
        PrintStream before = System.err;
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setErr(new PrintStream(said));
        System.setProperty("determino.log", on);
        try {
            gave[0] = work.get();
        } finally {
            System.clearProperty("determino.log");
            System.setErr(before);
        }
        return said.toString();
    }

    /** What begins and ends is said, and the search and the run are the same as without; off, nothing is said. */
    @Test
    void aFewLinesThatChangeNothing() {
        Object[] with = new Object[1], without = new Object[1];
        String said = err("true", () -> Determino.search(LogTest::twoAdd, 1000).toString(), with);
        assertEquals("", err("false", () -> Determino.search(LogTest::twoAdd, 1000).toString(), without));
        assertEquals(without[0], with[0]);
        assertTrue(said.contains("s  search begins: LogTest::twoAdd, depth first, with random orders between, at most 1,000 runs") && said.contains("s  the program's first step")
                && said.contains(" runs, 2 outcomes, nothing left to try"), said);

        said = err("true", () -> Determino.run(LogTest::twoAdd).line(), with);
        assertEquals("", err("false", () -> Determino.run(LogTest::twoAdd).line(), without));
        assertEquals(without[0], with[0]);
        assertTrue(said.contains("s  run begins: LogTest::twoAdd") && said.contains("s  run ends: RETURNED after "), said);

        said = err("true", () -> {
            try {
                return Determino.run(LogTest::twoAdd, "Bob to end");
            } catch (RuntimeException | AssertionError e) {
                return e.getMessage();
            }
        }, with);
        assertTrue(said.contains("s  fails: LogTest::twoAdd: "), said);
        System.out.println(said);
    }
}
