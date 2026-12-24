package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The rewriter's sites, as {@link Sites} keys them. */
class SitesTest {
    /** Two classes of one simple name, with a call at the same line and ordinal, hand over their own arguments. */
    @Test
    void aHandOverIsKeptPerClass() {
        Program p = new Program(getClass().getClassLoader());
        p.guestClass("examples.handover.a.Worker");
        p.guestClass("examples.handover.b.Worker");
        List<String> handedOver = new ArrayList<>();
        for (int id = 0; id < p.sites.size(); id++) {
            Sites.HandOver h = p.sites.handOver(id);
            if (h != null) {
                handedOver.add(p.sites.get(h.arguments()[0][0]).owner());
            }
        }
        assertEquals(List.of("examples.handover.a.Worker", "examples.handover.b.Worker"), handedOver);
    }

    /**
     * How a loop is treated is worked out once for a program and its rules, not again in each run; other rules, and a loop
     * found later, have their own.
     */
    @Test
    void whatRulesSayOfALoopIsWorkedOutOnceForAllRuns() {
        Sites sites = new Sites();
        int first = sites.call("a.B", "loop 0", "B.wait:3", "a.B");
        Loops.Table table = sites.loops(new LoopRules(List.of("a.B#wait[1]"), List.of(), List.of(), true));
        Loops.LoopSite spin = table.get(first);
        assertEquals(LoopRules.Treat.SPIN, spin.treat);

        int later = -1;
        for (int i = 1; i <= 200; i++) { // More than the table first has room for.
            later = sites.call("a.B", "loop " + i, "B.wait:" + (3 + i), "a.B");
        }
        assertEquals(LoopRules.Treat.FOUND, table.get(later).treat);

        Loops.Table again = sites.loops(new LoopRules(List.of("a.B#wait[1]"), List.of(), List.of(), true));
        assertSame(spin, again.get(first));
        assertEquals(LoopRules.Treat.FOUND, sites.loops(LoopRules.NONE).get(first).treat);
    }

    /**
     * A site's key and location are read without the lock; a slot not seen yet (null here, as an unpublished write
     * would read) gives the same strings, made from the site.
     */
    @Test
    void aSlotNotSeenYetGivesTheSameKeyAndLocation() throws Exception {
        Sites sites = new Sites();
        int id = sites.field("a.b.Owner", "count", false, false, "Owner.java:3", 0, "a.b.Owner");
        int st = sites.field("a.b.Owner", "total", true, false, "Owner.java:4", 1, "a.b.Owner");
        Sites.Site site = sites.get(id), stat = sites.get(st);
        List<String> before = List.of(sites.key(site), sites.location(site, "o"), sites.location(stat, null));
        assertEquals(List.of("a.b.Owner.count", "o.count", "Owner.total"), before);
        for (String array : List.of("keys", "dotted", "statics")) {
            java.lang.reflect.Field f = Sites.class.getDeclaredField(array);
            f.setAccessible(true);
            String[] slots = ((String[]) f.get(sites)).clone();
            slots[id] = null;
            slots[st] = null;
            f.set(sites, slots);
        }
        assertEquals(before, List.of(sites.key(site), sites.location(site, "o"), sites.location(stat, null)));
    }
}
