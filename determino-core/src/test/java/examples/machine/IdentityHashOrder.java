package examples.machine;
import java.util.*;
public class IdentityHashOrder {
    public static void main(String[] a) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) sb.append(Integer.toHexString(System.identityHashCode(new Object()))).append(' ');
        Set<Object> set = new HashSet<>(); List<Object> objs = new ArrayList<>();
        for (int i = 0; i < 6; i++) { Object o = new Object(); objs.add(o); set.add(o); }
        for (Object o : set) sb.append(objs.indexOf(o));
        String s = "a" + i("x"); // String hash is specified, not identity
        sb.append(' ').append(s.hashCode() == ("a" + "x").hashCode());
        System.out.println(sb);
    }
    static String i(String s) { return s.intern(); }
}
