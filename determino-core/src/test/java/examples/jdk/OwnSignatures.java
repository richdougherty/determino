package examples.jdk;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.http.WebSocket;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Methods of the JDK's interfaces that take or return a class of {@code java.util.concurrent}, implemented by the program
 * and called by it, as a connection pool calls a driver's {@code Connection.setNetworkTimeout(Executor, int)}.
 */
public final class OwnSignatures {
    private OwnSignatures() {}

    private static class Listener implements WebSocket.Listener {
        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            return CompletableFuture.supplyAsync(() -> "text " + data + " " + last);
        }
    }

    /** Has it from its superclass. */
    private static final class Inheriting extends Listener {}

    private interface Named extends WebSocket.Listener {}

    /** By the JDK's interface, by one of the program's that extends it, and by the class. */
    public static String implemented() {
        WebSocket.Listener listener = new Listener();
        WebSocket.Listener inheriting = new Inheriting();
        Named named = new Named() {
            @Override
            public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
                return CompletableFuture.completedFuture("named " + data);
            }
        };
        return listener.onText(null, "a", true).toCompletableFuture().join()
                + ", " + inheriting.onText(null, "b", false).toCompletableFuture().join()
                + ", " + named.onText(null, "c", false).toCompletableFuture().join()
                + ", " + new Inheriting().onText(null, "d", false).toCompletableFuture().join();
    }

    /** A driver's: what the test doesn't call does nothing. */
    private static class Driver implements Connection {
        final StringBuffer log = new StringBuffer();

        @Override
        public void setNetworkTimeout(Executor executor, int millis) {
            executor.execute(() -> log.append("timeout ").append(millis).append(' '));
        }

        @Override
        public void abort(Executor executor) {
            executor.execute(() -> log.append("aborted "));
        }

        @Override
        public java.sql.Statement createStatement() { return null; }

        @Override
        public java.sql.PreparedStatement prepareStatement(String a) { return null; }

        @Override
        public java.sql.CallableStatement prepareCall(String a) { return null; }

        @Override
        public String nativeSQL(String a) { return null; }

        @Override
        public void setAutoCommit(boolean a) {}

        @Override
        public boolean getAutoCommit() { return false; }

        @Override
        public void commit() {}

        @Override
        public void rollback() {}

        @Override
        public void close() {}

        @Override
        public boolean isClosed() { return false; }

        @Override
        public java.sql.DatabaseMetaData getMetaData() { return null; }

        @Override
        public void setReadOnly(boolean a) {}

        @Override
        public boolean isReadOnly() { return false; }

        @Override
        public void setCatalog(String a) {}

        @Override
        public String getCatalog() { return null; }

        @Override
        public void setTransactionIsolation(int a) {}

        @Override
        public int getTransactionIsolation() { return 0; }

        @Override
        public java.sql.SQLWarning getWarnings() { return null; }

        @Override
        public void clearWarnings() {}

        @Override
        public java.sql.Statement createStatement(int a, int b) { return null; }

        @Override
        public java.sql.PreparedStatement prepareStatement(String a, int b, int c) { return null; }

        @Override
        public java.sql.CallableStatement prepareCall(String a, int b, int c) { return null; }

        @Override
        public void setTypeMap(java.util.Map<String, Class<?>> a) {}

        @Override
        public void setHoldability(int a) {}

        @Override
        public int getHoldability() { return 0; }

        @Override
        public java.sql.Savepoint setSavepoint() { return null; }

        @Override
        public java.sql.Savepoint setSavepoint(String a) { return null; }

        @Override
        public void rollback(java.sql.Savepoint a) {}

        @Override
        public void releaseSavepoint(java.sql.Savepoint a) {}

        @Override
        public java.sql.Statement createStatement(int a, int b, int c) { return null; }

        @Override
        public java.sql.PreparedStatement prepareStatement(String a, int b, int c, int d) { return null; }

        @Override
        public java.sql.CallableStatement prepareCall(String a, int b, int c, int d) { return null; }

        @Override
        public java.sql.PreparedStatement prepareStatement(String a, int b) { return null; }

        @Override
        public java.sql.PreparedStatement prepareStatement(String a, int[] b) { return null; }

        @Override
        public java.sql.PreparedStatement prepareStatement(String a, String[] b) { return null; }

        @Override
        public java.sql.Clob createClob() { return null; }

        @Override
        public java.sql.Blob createBlob() { return null; }

        @Override
        public java.sql.NClob createNClob() { return null; }

        @Override
        public java.sql.SQLXML createSQLXML() { return null; }

        @Override
        public boolean isValid(int a) { return false; }

        @Override
        public void setClientInfo(String a, String b) {}

        @Override
        public void setClientInfo(java.util.Properties a) {}

        @Override
        public String getClientInfo(String a) { return null; }

        @Override
        public java.util.Properties getClientInfo() { return null; }

        @Override
        public java.sql.Array createArrayOf(String a, Object[] b) { return null; }

        @Override
        public java.sql.Struct createStruct(String a, Object[] b) { return null; }

        @Override
        public void setSchema(String a) {}

        @Override
        public String getSchema() { return null; }

        @Override
        public int getNetworkTimeout() { return 0; }

        @Override
        public java.util.Map<String, Class<?>> getTypeMap() {
            return null;
        }

        /** Of its superinterface's, java.sql.Wrapper. */
        @Override
        public <T> T unwrap(Class<T> type) {
            return null;
        }

        @Override
        public boolean isWrapperFor(Class<?> type) {
            return false;
        }
    }

    private interface Pooled extends Connection {}

    /** A pool's wrapper around a driver's. */
    private static final class Wrapper extends Driver implements Pooled {
        final Connection to;

        Wrapper(Connection to) {
            this.to = to;
        }

        @Override
        public void setNetworkTimeout(Executor executor, int millis) {
            try {
                to.setNetworkTimeout(executor, millis + 1);
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** By the JDK's interface, one of the program's that extends it, and the class; the method its own or inherited. */
    public static String connected() throws SQLException {
        Driver driver = new Driver();
        Wrapper wrapper = new Wrapper(driver);
        Connection c = wrapper;
        Pooled pooled = wrapper;
        c.setNetworkTimeout(Runnable::run, 1);
        pooled.setNetworkTimeout(Runnable::run, 2);
        wrapper.setNetworkTimeout(Runnable::run, 3);
        c.abort(Runnable::run);
        pooled.abort(Runnable::run);
        return driver.log + "/ " + wrapper.log;
    }

    private static Connection connection(InvocationHandler handler) {
        return (Connection)
                Proxy.newProxyInstance(OwnSignatures.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    /** By a proxy: as JDBC's wrappers and mocks are. */
    public static String proxied() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        StringBuffer log = new StringBuffer();
        Connection c = connection((proxy, method, args) -> {
            log.append(method.getName()).append(' ').append(args.length);
            ((Executor) args[0]).execute(() -> log.append(" on the pool "));
            return null;
        });
        c.setNetworkTimeout(pool, 5);
        c.abort(pool);
        pool.shutdown();
        pool.awaitTermination(1, java.util.concurrent.TimeUnit.MINUTES);
        return log.length() + "";
    }

    /** What it throws comes as it was thrown. */
    public static String thrown() {
        Connection c = connection((proxy, method, args) -> {
            throw new SQLException("no " + method.getName());
        });
        try {
            c.setNetworkTimeout(Runnable::run, 5);
            return "nothing";
        } catch (SQLException e) {
            return e.getMessage();
        }
    }

    public static String none() throws SQLException {
        Connection c = null;
        try {
            c.setNetworkTimeout(Runnable::run, 5);
            return "nothing";
        } catch (NullPointerException e) {
            return "null";
        }
    }
}
