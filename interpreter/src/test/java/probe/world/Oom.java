package probe.world;

import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/** Fills a heap that has a size (World.heap): the soft reference is cleared before OutOfMemoryError comes, and the error can be caught. */
public class Oom {
    public static Object run() {
        SoftReference<byte[]> soft = new SoftReference<>(new byte[50_000]);
        WeakReference<byte[]> weak = new WeakReference<>(new byte[50_000]);
        List<byte[]> held = new ArrayList<>();
        boolean softSeenAfterWeakCleared = false;
        try {
            while (true) {
                held.add(new byte[50_000]);
                byte[] scratch = new byte[20_000]; // garbage: the first collections need clear nothing soft
                softSeenAfterWeakCleared |= weak.get() == null && soft.get() != null;
            }
        } catch (OutOfMemoryError e) {
            boolean many = held.size() > 3;
            held = null;
            return "OutOfMemoryError caught" + (many ? "" : " too early") + "; soft reference " + (soft.get() == null ? "cleared" : "kept")
                + (softSeenAfterWeakCleared ? ", and it outlived the weak one" : "");
        }
    }
}
