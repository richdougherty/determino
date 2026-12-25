package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.interp.Platform;
import org.junit.jupiter.api.Test;

class MomentTest {
    static int count;
    static volatile int inside;
    static final Object lock = new Object();

    static String twoAdds() throws InterruptedException {
        Thread other = new Thread(() -> count++, "other");
        other.start();
        count++;
        other.join();
        return "" + count;
    }

    static void visit() {
        inside = inside + 1;
        inside = inside - 1;
    }

    static String withoutALock() throws InterruptedException {
        Thread other = new Thread(MomentTest::visit, "other");
        other.start();
        visit();
        other.join();
        return "done";
    }

    static String underALock() throws InterruptedException {
        Thread other = new Thread(() -> {
            synchronized (lock) {
                visit();
            }
        }, "other");
        other.start();
        synchronized (lock) {
            visit();
        }
        other.join();
        return "done";
    }

    @Test
    void aRunThatASearchFoundIsMadeAgainAndTold() {
        Run lost = Determino.search(MomentTest::twoAdds, 1000).run("1");
        assertEquals("1", lost.again().outcome());
        String told = lost.told();
        System.out.println(told);
        assertTrue(told.contains("other writes MomentTest.count"), told);
        assertTrue(told.contains("MomentTest.java:"), told);
    }

    @Test
    void theWorldAtEachMomentOfARun() {
        Run run = Determino.run(MomentTest::twoAdds);
        Set<Object> counts = new TreeSet<>();
        for (int i = 0; i <= run.steps(); i++) {
            Object c = run.at(i).world().field(MomentTest.class, "count");
            counts.add(c == null ? "not loaded" : "" + c);
        }
        assertEquals(Set.of("0", "1", "2"), new TreeSet<>(counts.stream().filter(c -> !c.equals("not loaded")).toList()));
        assertThrows(IllegalArgumentException.class, () -> run.at(run.steps() + 1).world());
    }

    @Test
    void anotherWayFromAMoment() {
        Run run = Determino.run(MomentTest::twoAdds);
        assertEquals("2", run.outcome());
        Set<String> outcomes = new TreeSet<>();
        for (int i = 0; i < run.steps(); i++) {
            for (int option = 0; option < run.at(i).choices().size(); option++) {
                outcomes.add(run.at(i).fork(option).outcome());
            }
        }
        assertEquals(Set.of("1", "2"), outcomes);
    }

    static boolean atMostOneInside(World w) {
        return !(w.field(MomentTest.class, "inside") instanceof Integer n) || n <= 1;
    }

    @Test
    void aRuleForEveryMomentOfEveryRun() {
        Determino.search(MomentTest::underALock, 20_000).everywhere(MomentTest::atMostOneInside);
        AssertionError e = assertThrows(AssertionError.class, () -> Determino.search(MomentTest::withoutALock, 20_000).everywhere(MomentTest::atMostOneInside));
        System.out.println(e.getMessage());
        assertTrue(e.getMessage().startsWith("the rule is broken before step"), e.getMessage());
    }

    static int shared, mine;

    static String storesOneSharedAndOneOfItsOwn() throws InterruptedException {
        int[] seen = new int[1];
        Thread other = new Thread(() -> seen[0] = shared, "other");
        other.start();
        shared = 1;
        mine = 7;
        other.join();
        return "" + seen[0];
    }

    /** The store to mine, which no other thread looks at, goes to memory right after the one to shared: its 7 is not shared's. */
    @Test
    void aStepHasTheValueItStoredOrLoaded() {
        // From a run of a search: only there is it known that nobody else looks at mine.
        Run run = on(Platform.Arch.X86_64).search(MomentTest::storesOneSharedAndOneOfItsOwn, 20_000).run("0");
        boolean stored = false;
        for (int at = 0; at < run.steps(); at++) {
            for (int option = 0; option < run.at(at).choices().size(); option++) {
                String told = run.at(at).fork(option).told();
                assertFalse(told.contains("shared = 7"), told);
                stored |= told.contains("finishes a store to MomentTest.shared = 1");
            }
        }
        assertTrue(stored);
        String arm = on(Platform.Arch.AARCH64).search(ToyExamplesTest::publishPlainly, 20_000).run("0").told();
        assertTrue(arm.matches("(?s).*finishes a load of ToyExamplesTest.Box@\\w+.v = 0.*"), arm);
        String turns = Determino.search(MomentTest::twoAdds, 1000).run("1").told();
        assertTrue(turns.contains("other reads MomentTest.count = 0") && turns.contains("other writes MomentTest.count = 1"), turns);
    }

    private static Setup on(Platform.Arch arch) {
        return Determino.on(Platform.hotspot(arch, Platform.Tier.C2));
    }

    static class Item {
        String name;
        Item next;
        char kind = 'x';
        Integer boxed = 7;

        Item(String name) {
            this.name = name;
        }
    }

    static class Box {
        final Item[] items = new Item[2];
        long total;
        boolean full;
    }

    static Box box;

    static String fillsABox() throws InterruptedException {
        Box b = new Box();
        box = b;
        Thread other = new Thread(() -> {
            synchronized (b) {
                b.items[1] = new Item("second");
                b.total += 5;
            }
        }, "other");
        other.start();
        synchronized (b) {
            b.items[0] = new Item("first");
            b.total += 3;
        }
        other.join();
        b.full = true;
        return "done";
    }

    @Test
    void whatIsBehindAFieldByAPath() {
        Run run = Determino.run(MomentTest::fillsABox);
        World end = run.at(run.steps()).world();
        assertEquals("first", end.field(MomentTest.class, "box.items[0].name"));
        assertEquals('x', end.field(MomentTest.class, "box.items[1].kind"));
        assertEquals(7, end.field(MomentTest.class, "box.items[1].boxed"));
        assertEquals(8L, end.field(MomentTest.class, "box.total"));
        assertEquals(true, end.field(MomentTest.class, "box.full"));
        assertEquals(2, end.field(MomentTest.class, "box.items.length"));
        assertNull(end.field(MomentTest.class, "box.items[1].next.name"));
        assertEquals(2, ((java.util.List<?>) end.field(MomentTest.class, "box.items")).size());
        assertTrue(end.fields().get("MomentTest.box").toString().startsWith("MomentTest$Box@"), end.fields().toString());
        assertNull(run.at(0).world().field(MomentTest.class, "box.total"));
        for (String wrong : new String[] {"box.totl", "box.items[2]", "box.items.size", "box.total.x", "bx", "", ".box", "box..total", "box.items[", "[0]"}) {
            assertThrows(IllegalArgumentException.class, () -> end.field(MomentTest.class, wrong), wrong);
        }
    }

    @Test
    void whenAFieldChanged() {
        Run run = Determino.run(MomentTest::fillsABox);
        assertEquals(java.util.List.of(0L, 3L, 8L), run.changes(MomentTest.class, "box.total").stream().map(Run.Change::now).toList());
        assertEquals("other", run.changes(MomentTest.class, "box.total").get(2).step().who());
        java.util.Set<Object> holders = new java.util.HashSet<>();
        for (int i = 0; i <= run.steps(); i++) {
            holders.add(run.at(i).world().holder(MomentTest.class, "box"));
        }
        assertTrue(holders.contains("main") && holders.contains("other"), holders.toString());
    }

    @Test
    void goingOnWithSomethingChanged() {
        for (Setup on : new Setup[] {Determino.on(Platform.sequential()), Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2))}) {
            Run run = on.run(MomentTest::fillsABox);
            int step = run.changes(MomentTest.class, "box.total").get(1).step().number() + 1;
            Moment with = run.at(step).put(MomentTest.class, "box.total", 100L).put(MomentTest.class, "box.items[0].name", "another");
            assertEquals(100L, with.world().field(MomentTest.class, "box.total"));
            Run other = with.fork(0);
            World end = other.at(other.steps()).world();
            assertEquals(105L, end.field(MomentTest.class, "box.total"));
            assertEquals("another", end.field(MomentTest.class, "box.items[0].name"));
            assertEquals(8L, run.at(run.steps()).world().field(MomentTest.class, "box.total"));
            // It stays in the run: read back from its text, and forked again further on.
            Run read = Determino.again(MomentTest::fillsABox, other.line());
            assertEquals(other.path(), read.path());
            assertEquals(105L, read.at(read.steps()).world().field(MomentTest.class, "box.total"));
            Run again = other.at(other.steps() - 1).fork(0);
            assertEquals(105L, again.at(again.steps()).world().field(MomentTest.class, "box.total"));
            assertThrows(IllegalArgumentException.class, () -> run.at(step).put(MomentTest.class, "box.total", 100));
            assertThrows(IllegalArgumentException.class, () -> run.at(step).put(MomentTest.class, "box.items.length", 3));
            assertThrows(IllegalArgumentException.class, () -> run.at(0).put(MomentTest.class, "box.total", 1L));
            assertThrows(IllegalArgumentException.class, () -> run.at(step).put(MomentTest.class, "box", "text"));
        }
    }

    static int seen(Box of) {
        int first = count;
        boolean none = first == 0;
        String word = none ? "none" : "some";
        count = first + 1;
        return word.length() + of.items.length;
    }

    static String withLocals() throws InterruptedException {
        Box b = new Box();
        Thread other = new Thread(() -> count = count + 10, "other");
        other.start();
        int n = seen(b);
        other.join();
        return "" + n;
    }

    @Test
    void localVariablesByName() {
        Run run = Determino.search(MomentTest::withLocals, 100).run("6");
        int store = run.path().stream().filter(s -> s.who().equals("main") && s.what().startsWith("writes MomentTest.count")).findFirst().orElseThrow().number();
        java.util.Map<String, Object> locals = run.at(store).world().locals("main");
        assertEquals(java.util.List.of("of", "first", "none", "word"), java.util.List.copyOf(locals.keySet()));
        assertEquals((Integer) locals.get("first") == 0, locals.get("none"));
        assertTrue(locals.get("of").toString().startsWith("MomentTest$Box@"), locals.toString());
        assertTrue(Determino.run(MomentTest::fillsABox).path().stream().noneMatch(s -> s.what().contains("[L") || s.what().contains("[B")));
        assertThrows(IllegalArgumentException.class, () -> run.at(store).world().locals("nobody"));
        // Before the load of a processor that finishes loads late has ended.
        Setup arm = Determino.on(Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2));
        Run late = arm.search(MomentTest::withLocals, 50).run("6");
        boolean unknown = false;
        for (int i = 0; i < late.steps(); i++) {
            unknown |= "(not known yet)".equals(late.at(i).world().locals("main").get("first"));
        }
        assertTrue(unknown);
    }
}
