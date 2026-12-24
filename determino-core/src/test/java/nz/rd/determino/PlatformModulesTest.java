package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.JdbcDrivers;
import examples.PlatformModules;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** JDK classes outside java.base (java.sql) reach the guest. */
class PlatformModulesTest {
    private static final Object[] NO_ARGS = {new String[0]};

    @Test
    void javaSqlIsAvailable() {
        assertEquals("08000 2026-11-10 12", Scenario.of(PlatformModules.class, "main", NO_ARGS).run(Oracle.usual()).label());
    }

    /** Each run has its own DriverManager: the host's loads drivers through ServiceLoader once. */
    @Test
    void eachRunHasItsOwnDriverManager() {
        for (int i = 0; i < 2; i++) {
            assertEquals("own driver", Scenario.of(JdbcDrivers.class, "main", NO_ARGS).run(Oracle.usual()).label(), "run " + i);
        }
    }

    /** With java.util.concurrent inside, a guest Connection takes the pool's (surrogate) Executor. */
    @Test
    void jdbcTakesASurrogateExecutor() {
        assertEquals("executor passed, ran on the pool, timeout 1000",
                Scenario.of(JdbcDrivers.class, "networkTimeout").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
        for (int i = 0; i < 2; i++) {
            assertEquals("own driver", Scenario.of(JdbcDrivers.class, "main", NO_ARGS).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label(),
                    "run " + i);
        }
    }

    /** java.xml's API packages outside java.* and javax.* (org.xml.sax, org.w3c.dom) are the JDK's, not the guest's. */
    @Test
    void javaXmlIsAvailable() {
        assertEquals("a b c 1", Scenario.of(PlatformModules.class, "xml").run(Oracle.usual()).label());
    }

    /** {@code JdkGroups.CONCURRENCY} UNDER_TEST puts java.sql.* and javax.sql.* inside: a DataSource's getConnection gives the copy's Connection. */
    @Test
    void javaxSqlGoesInsideWithJavaSql() {
        assertEquals("connection null, login timeout 7", Scenario.of(PlatformModules.class, "dataSource").treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
        assertEquals("connection null, login timeout 7", Scenario.of(PlatformModules.class, "dataSource").run(Oracle.usual()).label());
    }
}
