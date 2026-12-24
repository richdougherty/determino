package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.ZoneId;
import java.util.Locale;
import java.util.TimeZone;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** What a program learns of the machine it runs on is the scenario's, never the host's: the same on every host. */
class HostFactsTest {
    private static String run(Scenario s) {
        return s.run(Oracle.usual()).label();
    }

    @Test
    void theProcessorsAreTheScenarios() {
        assertEquals("cpus=3", run(Scenario.of(examples.env.HostFacts.class, "processors")));
        assertEquals("cpus=8", run(Scenario.of(examples.env.HostFacts.class, "processors").processors(8)));
    }

    @Test
    void theJdksCodeInsideSizesItselfByThem() {
        // Three processors: a common pool of two, which CompletableFuture's async tasks go to on every JDK.
        assertEquals("parallelism=2 async=pool", run(Scenario.of(examples.env.HostFacts.class, "pools").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY)));
        // With two, a pool of one. Before JDK 25 that is too small for CompletableFuture, which gives each task a
        // thread; from 25 its async tasks always go to the (async) common pool.
        String async = Runtime.version().feature() < 25 ? "own thread" : "pool";
        assertEquals("parallelism=1 async=" + async, run(Scenario.of(examples.env.HostFacts.class, "pools").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).processors(2)));
        assertEquals("parallelism=7 async=pool", run(Scenario.of(examples.env.HostFacts.class, "pools").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).processors(8)));
    }

    @Test
    void theZoneLocaleAndCharsetAreTheScenarios() {
        // Before: the host JVM's (Etc/UTC, en-US here, no user.timezone property: "props=null,en,UTF-8"; the zone
        // Etc/UTC, not UTC).
        assertEquals("zone=UTC locale=en-US charset=UTF-8 props=UTC,en,UTF-8", run(Scenario.of(examples.env.HostFacts.class, "locale")));
        assertEquals("zone=Pacific/Auckland locale=tr-TR charset=UTF-8 props=Pacific/Auckland,tr,UTF-8",
                run(Scenario.of(examples.env.HostFacts.class, "locale").timeZone(ZoneId.of("Pacific/Auckland")).locale(Locale.of("tr", "TR"))));
    }

    @Test
    void theJdksCodeTakesThemWhereTheProgramGivesNone() {
        assertEquals("1970-01-01 00:00 UTC UTC 1.5 TITLE Saturday offset=0 zoneId=UTC", run(Scenario.of(examples.env.HostFacts.class, "inUse")));
        // Before: the host's zone and locale (here Etc/UTC and en-US), whatever the scenario.
        assertEquals("1970-01-01 12:00 NZST Pacific/Auckland 1,5 T\u0130TLE Cumartesi offset=13 zoneId=Pacific/Auckland",
                run(Scenario.of(examples.env.HostFacts.class, "inUse").timeZone(ZoneId.of("Pacific/Auckland")).locale(Locale.of("tr", "TR"))));
    }

    @Test
    void aProgramsDefaultsAreItsOwn() {
        TimeZone zone = TimeZone.getDefault();
        Locale locale = Locale.getDefault();
        assertEquals("zone=Asia/Tokyo 1,5 09:00", run(Scenario.of(examples.env.HostFacts.class, "setDefaults")));
        assertEquals("zone=UTC locale=en-US charset=UTF-8 props=UTC,en,UTF-8", run(Scenario.of(examples.env.HostFacts.class, "locale")));
        assertEquals(zone, TimeZone.getDefault());
        assertEquals(locale, Locale.getDefault());
    }
}
