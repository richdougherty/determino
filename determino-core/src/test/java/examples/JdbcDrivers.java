package examples;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * A JDBC driver found as real ones are: DriverManager loads it through ServiceLoader
 * (META-INF/services/java.sql.Driver), and its static initialiser registers it.
 */
public class JdbcDrivers {
    public static void main(String[] args) throws Exception {
        Driver d = DriverManager.getDriver("jdbc:fake:x");
        System.out.println(d == FakeDriver.INSTANCE ? "own driver" : "another sandbox's driver");
    }

    /**
     * A pool hands its connections an Executor for network timeouts, as HikariCP does at set-up:
     * {@code Connection.setNetworkTimeout(Executor, int)}. With java.util.concurrent as surrogates, that
     * Executor is a surrogate, so java.sql must be a surrogate too for the call to link.
     */
    public static String networkTimeout() throws Exception {
        java.util.concurrent.Executor[] seen = new java.util.concurrent.Executor[1];
        Connection c = (Connection) java.lang.reflect.Proxy.newProxyInstance(JdbcDrivers.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, m, a) -> {
                    if (m.getName().equals("setNetworkTimeout")) {
                        seen[0] = (java.util.concurrent.Executor) a[0];
                        return null;
                    }
                    if (m.getName().equals("getNetworkTimeout")) {
                        return 1000;
                    }
                    throw new java.sql.SQLFeatureNotSupportedException(m.getName());
                });
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        c.setNetworkTimeout(pool, 5000);
        java.util.concurrent.Future<String> f = pool.submit(() -> "ran on the pool");
        String result = (seen[0] == pool ? "executor passed" : "executor lost") + ", " + f.get() + ", timeout " + c.getNetworkTimeout();
        pool.shutdown();
        return result;
    }

    public static final class FakeDriver implements Driver {
        static final FakeDriver INSTANCE = new FakeDriver();

        static {
            try {
                DriverManager.registerDriver(INSTANCE);
            } catch (SQLException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        @Override public Connection connect(String url, Properties info) { return null; }
        @Override public boolean acceptsURL(String url) { return url.startsWith("jdbc:fake:"); }
        @Override public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) { return new DriverPropertyInfo[0]; }
        @Override public int getMajorVersion() { return 1; }
        @Override public int getMinorVersion() { return 0; }
        @Override public boolean jdbcCompliant() { return false; }
        @Override public Logger getParentLogger() { return Logger.getGlobal(); }
    }
}
