package nz.rd.determino.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.internal.engine.Body;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Programs;
import nz.rd.determino.internal.engine.toy.Toy;
import org.junit.jupiter.api.Test;

/** {@link Oracle#surw}: a seed is a schedule, every run replays, and it finds the races the others find. */
class SurwTest {
    private static Oracle.Profile profile(Body p) {
        return Oracle.Profile.of(o -> Engine.run(p, new Config(o)));
    }

    private static Set<String> labels(Body p, int runs) {
        Oracle.Profile profile = profile(p);
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < runs; seed++) {
            Outcome o = Engine.run(p, new Config(Oracle.surw(seed, profile)));
            seen.add(o.label());
            assertEquals(o.label(), Engine.run(p, new Config(Oracle.replay(o.schedule(), false))).label(), o.schedule().toString());
        }
        return seen;
    }

    @Test
    void profilesTheRacedTargets() {
        Oracle.Profile p = profile(Programs.racyCounter(10));
        assertFalse(p.targets.isEmpty(), p.toString());
        assertTrue(p.counts.values().stream().mapToLong(Long::longValue).sum() > 0, p.toString());
    }

    @Test
    void aSeedIsASchedule() {
        Body p = Programs.racyCounter(10);
        Oracle.Profile profile = profile(p);
        Set<Schedule> schedules = new HashSet<>();
        for (long seed = 0; seed < 20; seed++) {
            Outcome a = Engine.run(p, new Config(Oracle.surw(seed, profile)));
            Outcome b = Engine.run(p, new Config(Oracle.surw(seed, profile)));
            assertEquals(a.schedule(), b.schedule());
            assertEquals(a.label(), b.label());
            schedules.add(a.schedule());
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
        assertFalse(labels(Programs.storeBuffering(Toy::tso, true), 60).contains("0 0"));
    }

    @Test
    void replaysRandomPrograms() {
        for (long p = 0; p < 10; p++) {
            labels(Programs.random(p, 3, 6, 2, Toy::tso), 10);
        }
    }

    @Test
    void anEmptyProfileIsARandomWalk() {
        Body p = Programs.racyCounter(10);
        Oracle.Profile none = new Oracle.Profile(Map.of(), Set.of());
        Set<String> seen = new TreeSet<>();
        for (long seed = 0; seed < 40; seed++) {
            seen.add(Engine.run(p, new Config(Oracle.surw(seed, none))).label());
        }
        assertTrue(seen.size() > 1, seen.toString());
    }
}
