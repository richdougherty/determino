import java.lang.invoke.*;
import java.util.concurrent.atomic.*;
/** Full fences and volatile stores with one load or none between them. */
public class Fence {
    int x, y; volatile int v; static int sink; final AtomicInteger a = new AtomicInteger();
    static final VarHandle X; static { try { X = MethodHandles.lookup().findVarHandle(Fence.class, "x", int.class); } catch (Exception e) { throw new Error(e); } }
    static int fenceLoadVolatileStore(Fence s) { s.x = 1; VarHandle.fullFence(); int r = s.y; s.v = 1; return r; }
    static int fenceLoadFence(Fence s) { s.x = 1; VarHandle.fullFence(); int r = s.y; VarHandle.fullFence(); return r; }
    static int fenceLoadCas(Fence s) { s.x = 1; VarHandle.fullFence(); int r = s.y; s.a.compareAndSet(0, 1); return r; }
    static int fenceLoad(Fence s) { s.x = 1; VarHandle.fullFence(); return s.y; }
    static int volatileLoadVolatile(Fence s) { s.v = 1; int r = s.y; s.v = 2; return r; }
    static int volatileStoreVolLoad(Fence s) { s.v = 1; int r = s.a.get(); s.v = 2; return r; }
    static int fenceVolLoadFence(Fence s) { s.x = 1; VarHandle.fullFence(); int r = s.a.get(); VarHandle.fullFence(); return r; }
    public static void main(String[] a) { int k = 0; int n = Integer.parseInt(a[0]);
        for (int i = 0; i < n; i++) { Fence s = new Fence(); k += fenceLoadVolatileStore(s) + fenceLoadFence(s) + fenceLoadCas(s) + fenceLoad(s) + volatileLoadVolatile(s) + volatileStoreVolLoad(s) + fenceVolLoadFence(s); }
        sink = k; System.out.println("ran " + n); }
}
