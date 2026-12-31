import com.zaxxer.hikari.*; import java.sql.*;
public class HikariH2 {
    public static void main(String[] a) throws Exception {
        HikariConfig c = new HikariConfig(); c.setJdbcUrl("jdbc:h2:mem:t;DB_CLOSE_DELAY=-1"); c.setMaximumPoolSize(2); try (HikariDataSource d = new HikariDataSource(c)) {
            try (Connection x = d.getConnection(); Statement s = x.createStatement()) { s.execute("create table p(id int primary key, name varchar(20))"); try (PreparedStatement q = x.prepareStatement("insert into p values(?, ?)")) { for (int i = 1; i <= 3; i++) { q.setInt(1, i); q.setString(2, "n" + i); q.addBatch(); } System.out.println(q.executeBatch().length); } }
            try (Connection x = d.getConnection(); ResultSet r = x.createStatement().executeQuery("select sum(id), max(name), count(*) from p where id > 1")) { r.next(); System.out.println(r.getInt(1) + " " + r.getString(2) + " " + r.getInt(3)); try { x.createStatement().execute("insert into p values(1, 'again')"); } catch (SQLException e) { System.out.println(e.getSQLState()); } }
        } System.out.println("closed");
    }
}
