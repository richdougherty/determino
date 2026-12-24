package examples.litmus;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;

/**
 * Store buffering with a fence between each thread's store and its load, called through a method handle: how Scala's
 * library calls {@code VarHandle.releaseFence}, which its own compiler can't name on JDK 8.
 */
public final class HandleFence {
    private HandleFence() {}

    static int x;
    static int y;

    private static MethodHandle fence(String name) {
        try {
            return MethodHandles.lookup().findStatic(VarHandle.class, name, MethodType.methodType(void.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void call(MethodHandle fence) {
        try {
            fence.invokeExact();
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    public static String storeBuffering(String name) throws InterruptedException {
        MethodHandle fence = fence(name);
        int[] r = new int[2];
        Thread a = new Thread(() -> {
            x = 1;
            call(fence);
            r[0] = y;
        });
        Thread b = new Thread(() -> {
            y = 1;
            call(fence);
            r[1] = x;
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return r[0] + ", " + r[1];
    }

    /** One thread that calls the fence as many times as it is told to, while another writes. */
    public static int fences(String name, int times) throws InterruptedException {
        MethodHandle fence = fence(name);
        Thread a = new Thread(() -> {
            for (int i = 0; i < times; i++) {
                call(fence);
            }
        });
        Thread b = new Thread(() -> x = 1);
        a.start();
        b.start();
        a.join();
        b.join();
        return x;
    }
}
