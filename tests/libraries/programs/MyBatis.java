import java.util.*;
import org.apache.ibatis.annotations.*;
import org.apache.ibatis.datasource.pooled.PooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;

public class MyBatis {
    public static class P { public int id; public String name; }
    public interface People {
        @Update("create table p (id int primary key auto_increment, name varchar(20))") void make();
        @Insert("insert into p (name) values (#{name})") @Options(useGeneratedKeys = true, keyProperty = "id") int add(P p);
        @Select("<script>select * from p where id in <foreach item='i' collection='ids' open='(' separator=',' close=')'>#{i}</foreach> order by id</script>") List<P> some(@Param("ids") List<Integer> ids);
        @Select("select count(*) from p") int count();
    }
    public static void main(String[] a) {
        Configuration c = new Configuration(new Environment("e", new JdbcTransactionFactory(), new PooledDataSource("org.h2.Driver", "jdbc:h2:mem:b;DB_CLOSE_DELAY=-1", "", "")));
        c.addMapper(People.class);
        SqlSessionFactory f = new SqlSessionFactoryBuilder().build(c);
        try (SqlSession s = f.openSession()) {
            People p = s.getMapper(People.class); p.make();
            for (String n : List.of("ann", "bob", "cat")) { P x = new P(); x.name = n; p.add(x); System.out.println(x.id); }
            s.commit();
            P x = new P(); x.name = "dan"; p.add(x); s.rollback();
            for (P y : p.some(List.of(3, 1))) System.out.println(y.id + y.name);
            System.out.println(p.count());
        }
    }
}
