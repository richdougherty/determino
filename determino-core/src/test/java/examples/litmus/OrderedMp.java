package examples.litmus;
import java.lang.invoke.*;
import java.util.concurrent.atomic.AtomicReferenceArray;
/**
 * Message passing through an array element, as JCTools' queues publish: a plain payload, then a release store of the
 * element (Unsafe.putOrderedObject, a VarHandle's setRelease, AtomicReferenceArray.lazySet); the reader's acquiring
 * load of the element, then the payload. Prints "null" or "7" on any JVM: never "0".
 */
public class OrderedMp {
  static final class Box { int payload; }
  static final sun.misc.Unsafe U;
  static final VarHandle AE = MethodHandles.arrayElementVarHandle(Object[].class);
  static { try { var f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); U = (sun.misc.Unsafe) f.get(null); } catch (Exception e) { throw new Error(e); } }
  public static String run(String how) throws InterruptedException {
    Object[] arr = new Object[1];
    AtomicReferenceArray<Object> ara = new AtomicReferenceArray<>(1);
    long base = U.arrayBaseOffset(Object[].class);
    Thread w = new Thread(() -> { Box b = new Box(); b.payload = 7;
      switch (how) { case "unsafe" -> U.putOrderedObject(arr, base, b); case "vh" -> AE.setRelease(arr, 0, b); default -> ara.lazySet(0, b); } });
    w.start();
    Object o = switch (how) { case "unsafe" -> U.getObjectVolatile(arr, base); case "vh" -> AE.getAcquire(arr, 0); default -> ara.get(0); };
    String r = o == null ? "null" : "" + ((Box) o).payload;
    w.join();
    return r;
  }
}
