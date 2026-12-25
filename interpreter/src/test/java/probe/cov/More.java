package probe.cov;

import java.util.Iterator;

/** Initialization order, stack traces, identity, messages of the JVM's own exceptions, default handlers. */
public class More {
    static StringBuilder log = new StringBuilder();
    static class A { static { log.append("A"); } static int x = note("Ax"); }
    static class B extends A { static { log.append("B"); } static final int C = 5; static int y = 2; }
    interface I { int K = note("I"); default void m() {} }
    interface J { int K = note("J"); void n(); }
    static class Impl implements I, J { public void n() {} }
    static int note(String s) { log.append(s); return 1; }
    static class Range implements Iterable<Integer> {
        final int n; Range(int n) { this.n = n; }
        public Iterator<Integer> iterator() { return new Iterator<>() { int i; public boolean hasNext() { return i < n; } public Integer next() { return i++; } }; }
    }
    static class P implements Cloneable { int[] a = {1}; int v = 2; @Override public P clone() throws CloneNotSupportedException { return (P) super.clone(); } }
    static int depth(int n) { return n == 0 ? new Throwable().getStackTrace().length : depth(n - 1); }
    static synchronized int locked() { return Thread.holdsLock(More.class) ? 1 : 0; }

    public static Object run() throws Exception {
        StringBuilder b = new StringBuilder();
        b.append(B.C).append(log).append('|').append(B.y).append(log).append('|'); new Impl().n(); b.append(log).append(' ');
        Exception e = new IllegalStateException("m", new Error("c"));
        StackTraceElement s = e.getStackTrace()[0];
        b.append(s.getClassName()).append('.').append(s.getMethodName()).append(s.getLineNumber() > 0).append(s.getFileName()).append(depth(4) - depth(0)).append(' ');
        b.append(s.toString().startsWith("probe.cov.More.run(More.java:")).append(e).append(' ');
        java.io.StringWriter sw = new java.io.StringWriter(); e.printStackTrace(new java.io.PrintWriter(sw)); b.append(sw.toString().lines().limit(2).map(String::strip).map(l -> l.replaceAll(":\\d+", ":N")).toList()).append(sw.toString().contains("Caused by: java.lang.Error: c")).append(' ');
        Object o = new Object(); b.append(o.hashCode() == System.identityHashCode(o)).append(o.equals(o)).append(o.toString().startsWith("java.lang.Object@")).append(' ');
        b.append(Integer.valueOf(127) == Integer.valueOf(127)).append(Integer.valueOf(128) == Integer.valueOf(128)).append(new String("ab").intern() == "ab").append("Aa".hashCode() == "BB".hashCode()).append(' ');
        int sum = 0; for (int i : new Range(5)) sum += i; b.append(sum).append(' ');
        P p = new P(); P q = p.clone(); b.append(q != p).append(q.a == p.a).append(q.v).append(' ');
        int[][] g = {{1, 2}, {3}}; int[][] h = g.clone(); b.append(h[0] == g[0]).append(h != g).append(' ');
        try { Object[] x = new Object[1]; x[1] = ""; } catch (ArrayIndexOutOfBoundsException x) { b.append(x.getMessage()).append(' '); }
        try { int[] x = new int[sum - 11]; } catch (NegativeArraySizeException x) { b.append(x.getMessage()).append(' '); }
        try { java.util.Objects.requireNonNull(null, "nn"); } catch (NullPointerException x) { b.append(x.getMessage()).append(' '); }
        try { Object x = "s"; Integer i = (Integer) x; } catch (ClassCastException x) { b.append(x.getMessage().startsWith("class java.lang.String cannot be cast to class java.lang.Integer")).append(' '); }
        try { throw new Error("x"); } catch (Throwable x) { b.append(x.getClass().getName()); } finally { b.append("f "); }
        b.append(locked());
        String[] seen = new String[1]; Thread.setDefaultUncaughtExceptionHandler((th, x) -> seen[0] = th.getName() + x.getMessage());
        Thread t = new Thread(() -> { throw new IllegalArgumentException("dflt"); }, "worker"); t.start(); t.join(); Thread.setDefaultUncaughtExceptionHandler(null); b.append(seen[0]).append(t.getState()).append(' ');
        Object lock = new Object(); boolean[] ready = new boolean[1];
        Thread n = new Thread(() -> { synchronized (lock) { ready[0] = true; lock.notifyAll(); } }); 
        synchronized (lock) { n.start(); while (!ready[0]) lock.wait(); } n.join(); b.append(ready[0]);
        switch ((char) ('a' + sum % 3)) { case 'a' -> b.append("a"); case 'b' -> b.append("b"); default -> b.append("?"); }
        long big = 1L << 40; switch ((int) (big >>> 38)) { case 4: b.append("four"); case 5: b.append("five"); break; default: b.append("none"); }
        return b.toString();
    }
}
