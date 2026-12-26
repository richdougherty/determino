/** A volatile store, then a lock that the thread already holds, then a volatile load. */
public class LockEmit { volatile int v1, v2; static int sink;
  static int a(LockEmit s) { s.v1 = 1; synchronized (s) { return s.v2; } }
  public static void main(String[] x) { int n = Integer.parseInt(x[0]); LockEmit s = new LockEmit(); int k = 0; synchronized (s) { for (int i = 0; i < n; i++) k += a(s); } sink = k; System.out.println("ran"); } }
