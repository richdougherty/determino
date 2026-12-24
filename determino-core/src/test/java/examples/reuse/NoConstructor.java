package examples.reuse;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * An object made without its constructor ({@code Unsafe.allocateInstance}), whose class nothing has initialised yet,
 * then used: with java.util.concurrent UNDER_TEST, {@code AtomicBoolean} is a copy whose own method needs its statics (a
 * {@code VarHandle}). The JVM initialises a class at {@code new}, a static's use or a static call, not because an
 * instance exists.
 */
public class NoConstructor {
    @SuppressWarnings("removal")
    public static void main(String[] args) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        sun.misc.Unsafe u = (sun.misc.Unsafe) f.get(null);
        AtomicBoolean b = (AtomicBoolean) u.allocateInstance(AtomicBoolean.class);
        System.out.println(b.compareAndSet(false, true) + " " + b.get());
    }
}
