package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import org.junit.jupiter.api.Test;

/** {@link Oracle#pos}: a seed is a schedule, every run replays, and it finds the races PCT finds. */
class PosTest {
    private static Set<String> labels(Body p, int runs) {
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < runs; seed++) {
            Outcome o = Engine.run(p, new Config(Oracle.pos(seed)));
            seen.add(o.label());
            assertEquals(o.label(), Engine.run(p, new Config(Oracle.replay(o.schedule(), false))).label(), o.schedule().toString());
        }
        return seen;
    }

    @Test
    void aSeedIsASchedule() {
        for (long seed = 0; seed < 20; seed++) {
            Outcome a = Engine.run(Programs.racyCounter(10), new Config(Oracle.pos(seed)));
            Outcome b = Engine.run(Programs.racyCounter(10), new Config(Oracle.pos(seed)));
            assertEquals(a.schedule(), b.schedule());
            assertEquals(a.label(), b.label());
        }
        Set<Schedule> schedules = new java.util.HashSet<>();
        for (long seed = 0; seed < 20; seed++) {
            schedules.add(Engine.run(Programs.racyCounter(10), new Config(Oracle.pos(seed))).schedule());
        }
        assertTrue(schedules.size() > 1, "seeds differ");
    }

    @Test
    void findsTheLostUpdate() {
        Set<String> seen = labels(Programs.racyCounter(20), 40);
        assertTrue(seen.stream().anyMatch(l -> !l.equals("count=40")), seen.toString());
    }

    @Test
    void delaysAStoreUnderTso() {
        assertTrue(labels(Programs.storeBuffering(Toy::tso, false), 60).contains("0 0"));
        assertTrue(!labels(Programs.storeBuffering(Toy::tso, true), 60).contains("0 0"));
    }

    @Test
    void replaysRandomPrograms() {
        for (long p = 0; p < 10; p++) {
            labels(Programs.random(p, 3, 6, 2, Toy::tso), 10);
        }
    }
}
