import java.nio.file.*;
import java.sql.*;

public class Derby {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("derby");
        System.setProperty("derby.system.home", d.toString());
        Sql.run("jdbc:derby:" + d.resolve("db") + ";create=true");
        try { DriverManager.getConnection("jdbc:derby:;shutdown=true"); } catch (SQLException e) { System.out.println(e.getSQLState()); }
        System.exit(0);
    }
}
