import java.nio.file.*;

public class Hsqldb {
    public static void main(String[] a) throws Exception {
        System.setProperty("hsqldb.reconfig_logging", "false");
        Path d = Files.createTempDirectory("hsql");
        Sql.run("jdbc:hsqldb:file:" + d.resolve("db") + ";shutdown=true;hsqldb.log_data=true");
        try (var c = java.sql.DriverManager.getConnection("jdbc:hsqldb:file:" + d.resolve("db") + ";shutdown=true"); var r = c.createStatement().executeQuery("select count(*) from t")) {
            r.next();
            System.out.println("again " + r.getInt(1));
        }
        System.exit(0);
    }
}
