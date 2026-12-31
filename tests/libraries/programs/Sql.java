import java.sql.*;

/** The same on each database: a table, a transaction taken back, a join, a wrong key. */
class Sql {
    static void run(String url) throws Exception {
        try (Connection c = DriverManager.getConnection(url); Statement s = c.createStatement()) {
            s.execute("create table t (id int primary key, n varchar(20))");
            try (PreparedStatement p = c.prepareStatement("insert into t values (?, ?)")) {
                for (int i = 0; i < 5; i++) { p.setInt(1, i); p.setString(2, "n" + i % 3); p.executeUpdate(); }
            }
            c.setAutoCommit(false);
            s.executeUpdate("delete from t where id > 2");
            c.rollback();
            c.setAutoCommit(true);
            try (ResultSet r = s.executeQuery("select n, count(*) from t group by n order by n")) { while (r.next()) System.out.println(r.getString(1) + " " + r.getInt(2)); }
            try { s.execute("insert into t values (1, 'x')"); } catch (SQLException e) { System.out.println(e.getSQLState()); }
            try (ResultSet r = s.executeQuery("select x.id from t x join t y on x.n = y.n and x.id < y.id order by x.id")) { while (r.next()) System.out.println(r.getInt(1)); }
        }
    }
}
