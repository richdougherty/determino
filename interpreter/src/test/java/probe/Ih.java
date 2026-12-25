package probe;
// A probe from determino 0.4's own tests, without its main.
import java.util.*;
public class Ih {
  record R(int n) {}
  static String order(Set<Object> s) { StringBuilder b = new StringBuilder(); for (int i = 0; i < 12; i++) s.add(new R(i)); for (Object o : s) b.append(((R) o).n()).append(' '); return b.toString(); }
  public static String identity() { return order(Collections.newSetFromMap(new IdentityHashMap<>())); }
  public static String hash() { return order(new HashSet<>()); }
  public static String plainObjects() { Map<Object,Integer> m = new HashMap<>(); for (int i = 0; i < 12; i++) m.put(new Object(), i); return m.values().toString(); }
}
