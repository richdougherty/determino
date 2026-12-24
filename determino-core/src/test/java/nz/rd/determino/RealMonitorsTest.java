package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Guest code run inside a real JDK class's real monitor (a lambda, a key's hashCode, an argument's toString)
 * that gives up the baton there must not leave the next thread blocked for real on that monitor.
 */
class RealMonitorsTest {
    private static void check(String method, int seeds) {
        for (long seed = 0; seed < seeds; seed++) {
            Outcome o = Scenario.of(examples.RealMonitors.class, method).run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
            assertEquals("60", o.label(), method + " seed " + seed);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"vectorIterator", "propertiesStore"})
    void guestCodeInsideAJdkMonitorDoesNotDeadlock(String method) {
        check(method, 6);
    }

    @ParameterizedTest
    @ValueSource(strings = {"synchronizedMap", "synchronizedMapViews", "properties", "propertiesSubclass", "vector", "stringBuffer"})
    void guestCodeInsideAJdkMonitorDoesNotDeadlockWhenSwitchedThere(String method) {
        check(method, 6);
    }

    /** In the usual order nobody is switched inside the monitor: what holds today for all of them. */
    @ParameterizedTest
    @ValueSource(strings = {"synchronizedMap", "synchronizedMapViews", "properties", "propertiesSubclass", "vector",
            "vectorIterator", "stringBuffer", "propertiesStore"})
    void theUsualRunCompletes(String method) {
        check(method, 1);
    }

    /**
     * With java.util inside, Properties (left outside) crosses as the run's Map: its synchronized methods, named by the
     * run's descriptors, still take the sandbox's monitor first (JdkCallsRt.jdkLock matches them by the JDK's).
     */
    @ParameterizedTest
    @ValueSource(strings = {"properties", "propertiesSubclass"})
    void propertiesAsTheRunsMapDoesNotDeadlock(String method) {
        check(method, 6);
    }
}
