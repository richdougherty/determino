package examples.arrays;
import java.lang.invoke.*;
/**
 * An object with final fields published through an array element (a plain store, a VarHandle, Unsafe plain,
 * ordered, volatile and atomic stores, as JCTools' queues do, and jdk.internal.misc.Unsafe's release through a
 * facade), read by another thread (by a volatile, acquire or plain read): once it has the reference it must see the finals
 * (JLS 17.5; on AArch64 HotSpot's barrier at the end of the constructor and the reader's address dependency). Prints
 * "null" or "12".
 */
public class FinalViaArray {
  static final class Box { final int a; final int b; Box(int a, int b) { this.a = a; this.b = b; } }
  static final VarHandle AE = MethodHandles.arrayElementVarHandle(Object[].class);
  static final sun.misc.Unsafe U;
  static { try { var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); U = (sun.misc.Unsafe) f.get(null); } catch (Exception e) { throw new Error(e); } }
  public static String run(String how) throws InterruptedException {
    Object[] arr = new Object[1];
    long base = U.arrayBaseOffset(Object[].class);
    Thread w = new Thread(() -> {
      Box b = new Box(1, 2);
      switch (how) {
        case "plain" -> arr[0] = b;
        case "vhPlain" -> AE.set(arr, 0, b);
        case "unsafePlain", "unsafePlainRead" -> U.putObject(arr, base, b);
        case "unsafeVolatile" -> U.putObjectVolatile(arr, base, b);
        case "internalRelease" -> org.agrona.UnsafeApi.putReferenceRelease(arr, base, b);
        case "unsafeCas" -> U.compareAndSwapObject(arr, base, null, b);
        default -> U.putOrderedObject(arr, base, b);
      }
    });
    w.start();
    Object o;
    switch (how) {
      case "plain" -> o = arr[0];
      case "vhPlain" -> o = AE.getVolatile(arr, 0);
      case "unsafePlainRead" -> o = U.getObject(arr, base);
      case "internalRelease" -> o = org.agrona.UnsafeApi.getReferenceAcquire(arr, base);
      default -> o = U.getObjectVolatile(arr, base);
    }
    String r = o == null ? "null" : ((Box) o).a + "" + ((Box) o).b;
    w.join();
    return r;
  }
}
