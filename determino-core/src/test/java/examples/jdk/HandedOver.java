package examples.jdk;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** A map that one thread puts into and hands to another by a flag, in one of the ways the JDK gives to access the flag. */
public class HandedOver {
    private static final VarHandle FLAG;
    private static final VarHandle FLAGS = MethodHandles.arrayElementVarHandle(int[].class);

    static {
        try {
            FLAG = MethodHandles.lookup().findVarHandle(HandedOver.class, "flag", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private int flag;
    private final int[] flags = new int[1];
    private final AtomicInteger atomic = new AtomicInteger();

    private void raise(String how) {
        switch (how) {
            case "setOpaque" -> FLAG.setOpaque(this, 1);
            case "setRelease" -> FLAG.setRelease(this, 1);
            case "setVolatile" -> FLAG.setVolatile(this, 1);
            case "getAndSetAcquire" -> FLAG.getAndSetAcquire(this, 1);
            case "getAndSetRelease" -> FLAG.getAndSetRelease(this, 1);
            case "compareAndSet" -> FLAG.compareAndSet(this, 0, 1);
            case "releaseFence, setOpaque" -> {
                VarHandle.releaseFence();
                FLAG.setOpaque(this, 1);
            }
            case "atomic setOpaque" -> atomic.setOpaque(1);
            case "atomic lazySet" -> atomic.lazySet(1);
            case "atomic incrementAndGet" -> atomic.incrementAndGet();
            case "element setOpaque" -> FLAGS.setOpaque(flags, 0, 1);
            case "element setRelease" -> FLAGS.setRelease(flags, 0, 1);
            default -> throw new IllegalArgumentException(how);
        }
    }

    private boolean raised(String how) {
        switch (how) {
            case "getOpaque":
                return (int) FLAG.getOpaque(this) == 1;
            case "getAcquire":
                return (int) FLAG.getAcquire(this) == 1;
            case "getVolatile":
                return (int) FLAG.getVolatile(this) == 1;
            case "compareAndSet":
                return FLAG.compareAndSet(this, 1, 2);
            case "failed compareAndSet":
                return !FLAG.compareAndSet(this, 0, 0);
            case "weakCompareAndSetRelease":
                return FLAG.weakCompareAndSetRelease(this, 1, 2);
            case "atomic getOpaque":
                return atomic.getOpaque() == 1;
            case "atomic get":
                return atomic.get() == 1;
            case "element getOpaque":
                return (int) FLAGS.getOpaque(flags, 0) == 1;
            case "element getAcquire":
                return (int) FLAGS.getAcquire(flags, 0) == 1;
            default:
                throw new IllegalArgumentException(how);
        }
    }

    /** {@code acquireFence}: with one after the flag is seen. */
    public static String handOver(String raise, String look, String fence) throws InterruptedException {
        HandedOver h = new HandedOver();
        Map<Integer, Integer> m = new HashMap<>();
        Thread t = new Thread(() -> {
            m.put(1, 1);
            h.raise(raise);
        });
        t.start();
        while (!h.raised(look)) {
            Thread.onSpinWait();
        }
        if (fence.equals("acquireFence")) {
            VarHandle.acquireFence();
        }
        String saw = "" + m.get(1);
        t.join();
        return saw;
    }

    private static int plain;

    /** Two writes of one atomic, blind: neither thread has read what the other wrote, so the 0 may still be there. */
    public static String blindSets() throws InterruptedException {
        AtomicInteger at = new AtomicInteger();
        plain = 0;
        Thread t = new Thread(() -> {
            plain = 1;
            at.set(1);
        });
        t.start();
        at.set(2);
        int saw = plain;
        t.join();
        return saw + " " + at.get();
    }
}
