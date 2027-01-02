import java.lang.reflect.*; import java.util.*;
public class Reflected {
  interface Act { Object go() throws Throwable; }
  static void t(String n, Act a) { try { System.out.println(n + "=" + a.go()); } catch (Throwable e) { System.out.println(n + "! " + e); if (e.getCause() != null) System.out.println("  by " + e.getCause()); StackTraceElement[] s = e.getStackTrace(); for (int i = 0; i < Math.min(2, s.length); i++) System.out.println("   at " + s[i]); } }
  static boolean z = true; static byte b = 1; static char c = 'c'; static short s = 3; static int i = 4; static long j = 5; static float f = 6.5f; static double d = 7.25; static String t = "t"; static volatile int vi = 8;
  public int own = 9; private String hid = "h"; final int fin = (int) 10L; public volatile long vj = 11; protected Object o = "o"; static final Integer CON = new Integer(5);
  public int add(int a, long b) { return (int) (a + b); } private String say(Object x) { return "say " + x; } public static void no() {} static void bang() { throw new IllegalStateException("bang"); }
  public Reflected() {} private Reflected(int x) { own = x; } Reflected(String x, double y) { hid = x + y; }
  static abstract class Abs { public Abs() {} } interface In { default int m() { return 1; } }
  static class Sub extends Reflected { public int add(int a, long b) { return -1; } }
  public static void main(String[] a) throws Throwable {
    Reflected r = new Reflected(); String all = "zbcsijfd";
    for (char k : (all + "t").toCharArray()) { Field q = Reflected.class.getDeclaredField("" + k);
      t("get " + k, () -> q.get(null)); t("  Z", () -> q.getBoolean(null)); t("  B", () -> q.getByte(null)); t("  C", () -> q.getChar(null)); t("  S", () -> q.getShort(null)); t("  I", () -> q.getInt(null)); t("  J", () -> q.getLong(null)); t("  F", () -> q.getFloat(null)); t("  D", () -> q.getDouble(null));
      t(" setZ", () -> { q.setBoolean(null, false); return q.get(null); }); t(" setB", () -> { q.setByte(null, (byte) 65); return q.get(null); }); t(" setC", () -> { q.setChar(null, 'x'); return q.get(null); }); t(" setS", () -> { q.setShort(null, (short) 66); return q.get(null); }); t(" setI", () -> { q.setInt(null, 67); return q.get(null); }); t(" setJ", () -> { q.setLong(null, 68L); return q.get(null); }); t(" setF", () -> { q.setFloat(null, 69); return q.get(null); }); t(" setD", () -> { q.setDouble(null, 70); return q.get(null); });
      for (Object v : new Object[] {true, (byte) 1, 'd', (short) 2, 3, 4L, 5f, 6d, "s", null, new int[1], String.class}) t(" set " + (v instanceof int[] ? "ints" : v), () -> { q.set(null, v); return q.get(null); }); }
    t("own", () -> Reflected.class.getField("own").get(r)); t("null", () -> Reflected.class.getField("own").get(null)); t("other", () -> Reflected.class.getField("own").get("x")); t("class", () -> Reflected.class.getField("own").get(String.class));
    t("vj", () -> { Field q = Reflected.class.getField("vj"); q.set(r, 5); q.setInt(r, 6); return q.getLong(r) + r.vj; });
    t("fin", () -> { Reflected.class.getDeclaredField("fin").set(r, 1); return r.fin; }); t("fin2", () -> { Field q = Reflected.class.getDeclaredField("fin"); q.setAccessible(true); q.set(r, 1); return q.get(r); });
    t("con", () -> { Reflected.class.getDeclaredField("CON").set(null, 1); return 0; });
    t("String.hash", () -> String.class.getDeclaredField("hash").get("x")); t("String.hash set", () -> { String.class.getDeclaredField("hash").setInt("x", 1); return 0; });
    t("ArrayList.size", () -> ArrayList.class.getDeclaredField("size").get(new ArrayList<>())); t("AbstractList.modCount", () -> AbstractList.class.getDeclaredField("modCount").getInt(new ArrayList<>()));
    t("add", () -> Reflected.class.getMethod("add", int.class, long.class).invoke(r, 1, 2)); t("add virt", () -> Reflected.class.getMethod("add", int.class, long.class).invoke(new Sub(), 'a', (byte) 2));
    Method m = Reflected.class.getMethod("add", int.class, long.class);
    t("few", () -> m.invoke(r, 1)); t("nulls", () -> m.invoke(r, (Object[]) null)); t("bad", () -> m.invoke(r, 1, "x")); t("bad2", () -> m.invoke(r, 1L, 2)); t("bad3", () -> m.invoke(r, null, 2)); t("no one", () -> m.invoke(null, 1, 2)); t("wrong one", () -> m.invoke("s", 1, 2));
    t("say", () -> Reflected.class.getDeclaredMethod("say", Object.class).invoke(r, 5)); t("no", () -> Reflected.class.getMethod("no").invoke(null)); t("bang", () -> Reflected.class.getDeclaredMethod("bang").invoke(null));
    t("hidden", () -> AbstractList.class.getDeclaredMethod("removeRange", int.class, int.class).invoke(new ArrayList<>(), 0, 0)); t("private", () -> ArrayList.class.getDeclaredMethod("checkForComodification").invoke(new ArrayList<>()));
    t("private2", () -> HashMap.class.getDeclaredMethod("hash", Object.class).invoke(null, "a")); t("str", () -> String.class.getMethod("equalsIgnoreCase", String.class).invoke("a", 5)); t("iface", () -> Comparable.class.getMethod("compareTo", Object.class).invoke("a", "b"));
    t("list", () -> List.class.getMethod("addAll", Collection.class).invoke(new ArrayList<>(), "x"));
    t("new", () -> Reflected.class.getConstructor().newInstance().own); t("new priv", () -> Reflected.class.getDeclaredConstructor(int.class).newInstance(5).own); t("new 2", () -> Reflected.class.getDeclaredConstructor(String.class, double.class).newInstance("a", 5).hid); t("new few", () -> Reflected.class.getDeclaredConstructor(int.class).newInstance()); t("new bad", () -> Reflected.class.getDeclaredConstructor(int.class).newInstance("x"));
    t("abs", () -> Abs.class.getConstructor().newInstance()); t("new str", () -> String.class.getConstructor(char[].class).newInstance(new char[] {'q'})); t("new hidden", () -> Class.forName("java.util.Collections$EmptyList").getDeclaredConstructors()[0].newInstance()); t("new List", () -> ArrayList.class.getConstructor(int.class).newInstance(-1));
    t("newInstance", () -> Reflected.class.newInstance().own); t("ni iface", () -> In.class.newInstance()); t("ni int", () -> int.class.newInstance()); t("ni arr", () -> int[].class.newInstance()); t("ni none", () -> Integer.class.newInstance()); t("ni hidden", () -> Class.forName("java.util.Collections$EmptyList").newInstance()); t("ni str", () -> String.class.newInstance().length());
    t("toString", () -> Reflected.class.getDeclaredField("CON") + " " + m + " " + Reflected.class.getDeclaredConstructor(int.class) + " " + In.class.getMethod("m").isDefault());
  }
}
