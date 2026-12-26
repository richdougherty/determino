import java.util.*;

/** What Java leaves open: orders, and hashes of objects that have none of their own. */
public class Orders {
    static class Many { void a() {} void b() {} void c() {} void d() {} void e() {} void f() {} }

    public static void main(String[] args) {
        System.out.println(new Many().hashCode());
        System.out.println(Set.of("a", "b", "c", "d", "e", "f"));
        StringBuilder names = new StringBuilder();
        for (var m : Many.class.getDeclaredMethods()) names.append(m.getName());
        System.out.println(names);
        System.out.println(new java.security.SecureRandom().nextInt());
    }
}
