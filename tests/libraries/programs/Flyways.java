import java.nio.file.*;
import org.flywaydb.core.Flyway;

public class Flyways {
    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("fly");
        Files.writeString(d.resolve("V1__first.sql"), "create table t (id int);\ninsert into t values (1);\n");
        Files.writeString(d.resolve("V2__more.sql"), "insert into t values (2);\n");
        Flyway f = Flyway.configure().dataSource("jdbc:h2:mem:f;DB_CLOSE_DELAY=-1", "", "").locations("filesystem:" + d).load();
        System.out.println(f.migrate().migrationsExecuted);
        Files.writeString(d.resolve("V3__bad.sql"), "insert into nothing values (2);\n");
        try { f.migrate(); } catch (Exception e) { System.out.println(e.getClass().getSimpleName()); }
        for (var i : f.info().all()) System.out.println(i.getVersion() + " " + i.getDescription() + " " + i.getState());
        Files.writeString(d.resolve("V1__first.sql"), "create table t (id bigint);\n");
        try { f.validate(); } catch (Exception e) { System.out.println(e.getClass().getSimpleName()); }
    }
}
