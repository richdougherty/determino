import java.util.*;
/** What the errors say that the runtime itself throws. */
public class NullTexts { int f; Object o; long l; static int[] a; static NullTexts n; static Object[] oa; static String s; static List<String> li; static Throwable t;
 interface R { void run() throws Throwable; }
 static void go(String w, R r) { try { r.run(); System.out.println(w + " nothing"); } catch (Throwable e) { System.out.println(w + ": " + e.getClass().getName() + ": " + e.getMessage()); } }
 private int own(int x, long[] y, String... z) { return 1; }
 final void fin() {}
 static int unbox(Integer i) { return i; }
 static class Sub extends NullTexts { }
 static Sub sub;
 static void kept() { synchronized (n) { } }
 static void sw(String s) { switch (s) { case "a": break; } }
 enum E { A } static E e; static void sw2() { switch (e) { case A: break; } }
 public static void main(String[] x) throws Throwable {
  go("get", () -> System.out.println(n.f)); go("getL", () -> System.out.println(n.l)); go("put", () -> n.o = "");
  go("sub get", () -> System.out.println(sub.f)); go("sub call", () -> sub.fin());
  go("aget", () -> System.out.println(a[1])); go("aput", () -> a[1] = 2); go("oaput", () -> oa[1] = ""); go("len", () -> System.out.println(a.length));
  go("virtual", () -> s.length()); go("interface", () -> li.get(0)); go("private", () -> n.own(1, null)); go("final", () -> n.fin()); go("throw", () -> { throw t; });
  go("sync", () -> kept()); go("unbox", () -> unbox(null)); go("switch", () -> sw(null)); go("switch2", () -> sw2()); go("requireNonNull", () -> Objects.requireNonNull(null)); go("getClass", () -> n.getClass()); go("hash", () -> n.hashCode());
  go("clone", () -> a.clone()); go("copy", () -> System.arraycopy(null, 0, new int[1], 0, 1)); go("copy2", () -> System.arraycopy(new int[1], 0, null, 0, 1)); go("equals", () -> s.equals("")); go("isEmpty", () -> s.isEmpty()); go("charAt", () -> s.charAt(1)); go("compareTo", () -> "a".compareTo(s)); go("concat", () -> "a".concat(s)); go("new String", () -> new String((String) null)); go("new String2", () -> new String((byte[]) null)); go("valueOf", () -> String.valueOf((char[]) null));
  go("indexOf", () -> "a".indexOf((String) null)); go("sb", () -> new StringBuilder((String) null)); go("sb2", () -> ((StringBuilder) null).append(1)); go("unbox long", () -> { Long q = null; long z = q; });
  go("index", () -> System.out.println(new int[2][3][1].length + new int[0][0].length)); go("aioobe", () -> { int[] b = new int[1]; b[3] = 1; }); go("aioobe2", () -> { int[] b = new int[1]; System.out.println(b[-3]); });
  go("store", () -> { Object[] q = new String[1]; q[0] = 1; }); go("store2", () -> { Object[] q = new int[1][]; q[0] = new long[1]; }); go("cast", () -> { Object q = new int[1]; String w = (String) q; }); go("cast2", () -> { Object q = "a"; Map<?,?> w = (Map<?,?>) q; }); go("cast3", () -> { Object q = "a"; Object w = (Integer[]) q; });
  go("neg", () -> { int q = -2; Object w = new int[q]; }); go("neg2", () -> { int q = -2; Object w = new int[1][q]; }); go("div", () -> { int q = 0; q = 1 / q; }); go("rem", () -> { long q = 0; q = 1 % q; });
  go("copy3", () -> System.arraycopy(new int[1], 0, new long[1], 0, 1)); go("copy4", () -> System.arraycopy(new int[1], 1, new int[1], 0, 1)); go("copy5", () -> System.arraycopy("", 1, new int[1], 0, 1)); go("copy6", () -> System.arraycopy(new int[1], 0, "", 0, 1)); go("copy7", () -> System.arraycopy(new int[1], 0, new int[1], 0, -1)); go("copy8", () -> System.arraycopy(new Object[]{1}, 0, new String[1], 0, 1)); go("copy9", () -> System.arraycopy(new int[1], 0, new Object[1], 0, 1));go("copy10", () -> System.arraycopy(new int[1], 0, new int[1], -1, 1));
  go("wait", () -> new Object().wait()); go("notify", () -> new Object().notifyAll()); go("newInstance", () -> Number.class.newInstance()); go("newInstance2", () -> Integer.class.newInstance()); go("clone2", () -> new NullTexts().clone()); go("fill", () -> fill(null)); go("sleep", () -> Thread.sleep(-1)); go("charAt2", () -> "abc".charAt(7)); go("substring", () -> "abc".substring(2, 1)); go("sbchar", () -> new StringBuilder("a").charAt(4)); go("parse", () -> Integer.parseInt("x")); go("list", () -> new ArrayList<>().get(1)); go("listof", () -> List.of(1).get(3)); go("optional", () -> Optional.empty().get());
 }
 static void fill(int[] q) { q[0] = 1; }
}
