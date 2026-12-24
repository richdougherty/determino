package examples.arrays;
/**
 * Write-to-read causality through Unsafe array elements, as MpmcArrayQueue's peek meets it: a writes x (volatile) then
 * releases y[0]; b acquires y[0], then stores z[0] plainly; c acquires z[0], then reads x. {@code 1 1 0} is forbidden
 * on ARMv8 (multi-copy atomic: the plain store is ordered after b's acquire, which saw a's release) and on x86.
 */
public class WrcUnsafe {
  static final sun.misc.Unsafe U;
  static { try { var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); U = (sun.misc.Unsafe) f.get(null); } catch (Exception e) { throw new Error(e); } }
  static final class S { volatile int x; }
  public static String run() throws InterruptedException {
    S s = new S(); long[] y = new long[1]; Object[] z = new Object[1]; int[] r = new int[3];
    long lb = U.arrayBaseOffset(long[].class), ob = U.arrayBaseOffset(Object[].class);
    Thread a = new Thread(() -> { s.x = 1; U.putOrderedLong(y, lb, 1L); });
    Thread b = new Thread(() -> { r[0] = (int) U.getLongVolatile(y, lb); U.putObject(z, ob, "z"); });
    Thread c = new Thread(() -> { r[1] = U.getObjectVolatile(z, ob) == null ? 0 : 1; r[2] = s.x; });
    a.start(); b.start(); c.start(); a.join(); b.join(); c.join();
    return r[0] + " " + r[1] + " " + r[2];
  }
}
