import static org.jooq.impl.DSL.*;
import java.sql.*;
import org.jooq.*;
import org.jooq.impl.*;

public class Jooq {
    public static void main(String[] a) throws Exception {
        System.setProperty("org.jooq.no-logo", "true"); System.setProperty("org.jooq.no-tips", "true");
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:j")) {
            DSLContext d = DSL.using(c, SQLDialect.H2);
            var id = field("id", SQLDataType.INTEGER); var n = field("n", SQLDataType.VARCHAR(10));
            d.createTable(table("t")).column(id).column(n).execute();
            d.insertInto(table("t"), id, n).values(1, "a").values(2, "b").values(3, "a").execute();
            System.out.println(d.select(n, count(), sum(id)).from("t").groupBy(n).orderBy(n).fetch());
            try { d.transaction(x -> { x.dsl().deleteFrom(table("t")).execute(); throw new IllegalStateException("back"); }); } catch (IllegalStateException e) { System.out.println(e.getMessage()); }
            System.out.println(d.fetchCount(table("t")));
            System.out.println(DSL.using(SQLDialect.POSTGRES).renderInlined(selectFrom("t").where(id.in(1, 2).and(n.likeIgnoreCase("A%"))).limit(3)));
        }
    }
}
