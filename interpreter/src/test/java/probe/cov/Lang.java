package probe.cov;

import java.util.ArrayList;
import java.util.List;

/** Language basics: arithmetic edges, switches, nested classes, interfaces, varargs, exceptions. */
public class Lang {
    interface Shape { double area(); default String name() { return "shape:" + kind(); } private String kind() { return getClass().getSimpleName(); } static Shape unit() { return () -> 1.0; } }
    sealed interface Expr permits Num, Add, Neg {}
    record Num(int v) implements Expr {}
    record Add(Expr l, Expr r) implements Expr {}
    record Neg(Expr e) implements Expr {}
    enum Color { RED, GREEN, BLUE; Color next() { return values()[(ordinal() + 1) % values().length]; } }
    static class Base<T> { T id(T t) { return t; } }
    static class Sub extends Base<String> { @Override String id(String t) { return t + "!"; } }
    static int sum(int... xs) { int s = 0; for (int x : xs) s += x; return s; }
    static int eval(Expr e) {
        if (e instanceof Num n) return n.v();
        if (e instanceof Add a) return eval(a.l()) + eval(a.r());
        if (e instanceof Neg(Expr inner)) return -eval(inner);
        throw new IllegalStateException();
    }
    static String sw(String s) { switch (s) { case "a": return "A"; case "bb": return "B"; default: return "?"; } }
    static int swe(Color c) { return switch (c) { case RED -> 1; case GREEN -> 2; case BLUE -> 3; }; }
    class Inner { int v = outer * 2; }
    int outer = 21;
    static class Res implements AutoCloseable { final List<String> log; final String n; Res(List<String> l, String n) { log = l; this.n = n; l.add("open" + n); } public void close() { log.add("close" + n); if (n.equals("2")) throw new IllegalStateException("c2"); } }

    public static Object run() {
        StringBuilder b = new StringBuilder();
        b.append(Integer.MAX_VALUE + 1).append(' ').append(Long.MIN_VALUE - 1).append(' ').append(-7 / 2).append(' ').append(-7 % 2).append(' ').append(Integer.MIN_VALUE / -1).append(' ');
        b.append(1 << 33).append(' ').append(1L << 65).append(' ').append(-8 >> 1).append(' ').append(-8 >>> 28).append(' ').append(-8L >>> 60).append(' ');
        b.append(0.0 / 0.0).append(' ').append(1.0 / 0).append(' ').append(-1.0 / 0).append(' ').append((int) Double.NaN).append(' ').append((int) 1e20).append(' ').append((long) -1e30).append(' ').append((int) 3.99f).append(' ').append((byte) 200).append(' ').append((char) 65601).append(' ').append((short) 70000).append(' ');
        b.append(5.5 % 2).append(' ').append(-5.5f % 2).append(' ').append(0.1 + 0.2).append(' ').append(0.1f + 0.2f).append(' ').append((float) 1e40).append(' ').append(Double.compare(0.0, -0.0)).append(' ').append(0.0 == -0.0).append(' ').append(Double.NaN == Double.NaN).append(' ');
        try { b.append(1 / (b.length() - b.length())); } catch (ArithmeticException e) { b.append("AE "); }
        try { b.append(1L % (long) (b.length() - b.length())); } catch (ArithmeticException e) { b.append("AE2 "); }
        b.append(sum()).append(sum(1, 2, 3)).append(' ').append(eval(new Add(new Num(3), new Neg(new Num(5))))).append(' ').append(sw("bb")).append(sw("zz")).append(swe(Color.BLUE.next())).append(' ');
        b.append(Color.valueOf("GREEN").ordinal()).append(Color.BLUE).append(' ').append(new Lang().new Inner().v).append(' ').append(Shape.unit().area()).append(' ');
        Shape sq = new Shape() { public double area() { return 4; } };
        b.append(sq.name().startsWith("shape:")).append(' ');
        Base<String> base = new Sub();
        b.append(base.id("x")).append(' ');
        List<String> log = new ArrayList<>();
        try (Res r1 = new Res(log, "1"); Res r2 = new Res(log, "2")) { log.add("body"); throw new RuntimeException("b"); } catch (RuntimeException e) { log.add(e.getMessage() + e.getSuppressed().length + e.getSuppressed()[0].getMessage()); } finally { log.add("fin"); }
        b.append(log).append(' ');
        Object o = new int[2][3];
        b.append(o instanceof int[][]).append(o instanceof Object[]).append(o instanceof int[]).append(((int[][]) o)[1].length).append(' ');
        Object s = new String[0];
        try { Object[] oa = (Object[]) s; oa = new Integer[1]; ((Object[]) oa)[0] = "s"; } catch (ArrayStoreException e) { b.append("ASE "); }
        try { Integer i = (Integer) (Object) "s"; } catch (ClassCastException e) { b.append("CCE "); }
        int[][][] m = new int[2][3][];
        b.append(m[1].length).append(m[1][2] == null).append(' ');
        long[] la = {1, 2, 3}; long[] lb = la.clone(); lb[0] = 9; b.append(la[0]).append(lb[0]).append(' ');
        String tb = """
            a
              b\
            c
            """;
        b.append(tb.length()).append(' ');
        var list = new ArrayList<Integer>(); for (var i = 0; i < 5; i++) list.add(i * i); int t = 0; for (var x : list) t += x; b.append(t).append(' ');
        char c = 'a'; c += 1; c++; b.append(c).append((int) c).append(' ');
        b.append(Long.MAX_VALUE * 2).append(' ').append(Math.floorMod(-7, 3)).append(Integer.toBinaryString(-8 >>> 29)).append(' ').append(Long.toHexString(Double.doubleToLongBits(1.5))).append(' ').append(Float.intBitsToFloat(0x7fc00000)).append(' ').append((double) Long.MAX_VALUE).append(' ').append((float) Integer.MAX_VALUE);
        synchronized (Lang.class) { b.append(Thread.holdsLock(Lang.class)); }
        Exception ex = new Exception("top", new RuntimeException("cause"));
        b.append(' ').append(ex.getCause().getMessage()).append(ex.getStackTrace().length > 0).append(ex.getStackTrace()[0].getMethodName());
        boolean as = false; assert !(as = true) || true; b.append(as == Lang.class.desiredAssertionStatus());
        label: for (int i = 0; i < 3; i++) { for (int j = 0; j < 3; j++) { if (j == 2) continue label; if (i == 2) break label; b.append(i).append(j); } }
        return b.toString();
    }
}
