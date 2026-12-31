import org.jdbi.v3.core.Jdbi; import org.jdbi.v3.core.mapper.reflect.ConstructorMapper; import org.jdbi.v3.sqlobject.SqlObjectPlugin; import org.jdbi.v3.sqlobject.statement.*; import java.util.*;
public class Jdbis {
    public record Person(int id, String name) {}
    public interface People { @SqlUpdate("insert into p values(?, ?)") void add(int id, String name); @SqlQuery("select * from p where id > ? order by id") List<Person> above(int id); }
    public static void main(String[] a) {
        Jdbi j = Jdbi.create("jdbc:h2:mem:t;DB_CLOSE_DELAY=-1").installPlugin(new SqlObjectPlugin()); j.registerRowMapper(ConstructorMapper.factory(Person.class));
        j.useHandle(h -> { h.execute("create table p(id int primary key, name varchar(20))"); People p = h.attach(People.class); for (int i = 1; i <= 3; i++) p.add(i, "n" + i); System.out.println(p.above(1)); });
        try { j.useTransaction(h -> { h.execute("insert into p values(9, 'x')"); throw new IllegalStateException("back"); }); } catch (IllegalStateException e) { System.out.println(e.getMessage()); }
        int n = j.withHandle(h -> h.createQuery("select count(*) from p where name like :n").bind("n", "n%").mapTo(Integer.class).one()); System.out.println(n);
    }
}
