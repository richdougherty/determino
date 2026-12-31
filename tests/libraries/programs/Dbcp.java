import java.sql.*;
import java.time.Duration;
import org.apache.commons.dbcp2.BasicDataSource;

/** A pool of two over a database in a file: a third has to wait, and gives up. */
public class Dbcp {
    public static void main(String[] a) throws Exception {
        java.nio.file.Path d = java.nio.file.Files.createTempDirectory("dbcp");
        try (BasicDataSource s = new BasicDataSource()) {
            s.setUrl("jdbc:h2:file:" + d.resolve("db").toString().replace('\\', '/')); s.setMaxTotal(2); s.setMaxWait(Duration.ofMillis(100)); s.setValidationQuery("select 1"); s.setTestOnBorrow(true);
            try (Connection x = s.getConnection(); Connection y = s.getConnection()) {
                x.createStatement().execute("create table t as select x id from system_range(1, 1000)");
                try (ResultSet r = y.createStatement().executeQuery("select sum(id) from t")) { r.next(); System.out.println(r.getInt(1)); }
                try { s.getConnection(); } catch (SQLException e) { System.out.println(e.getClass().getSimpleName() + " " + s.getNumActive()); }
            }
            System.out.println(s.getNumActive() + " " + s.getNumIdle());
        }
        try (Connection c = DriverManager.getConnection("jdbc:h2:file:" + d.resolve("db").toString().replace('\\', '/')); ResultSet r = c.createStatement().executeQuery("select count(*) from t")) { r.next(); System.out.println(r.getInt(1)); }
    }
}
