import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;

/** getAndAdd in each mode, its result used and not, with a plain read after it. */
public class Add {
    int y; int v; static int sink; final AtomicInteger a = new AtomicInteger();
    static final VarHandle V;
    static { try { V = MethodHandles.lookup().findVarHandle(Add.class, "v", int.class); } catch (Exception e) { throw new Error(e); } }

    static int used(Add s) { int k = (int) V.getAndAdd(s, 1); return s.y + k; }
    static int unused(Add s) { V.getAndAdd(s, 1); return s.y; }
    static int usedAcquire(Add s) { int k = (int) V.getAndAddAcquire(s, 1); return s.y + k; }
    static int unusedAcquire(Add s) { V.getAndAddAcquire(s, 1); return s.y; }
    static int usedRelease(Add s) { int k = (int) V.getAndAddRelease(s, 1); return s.y + k; }
    static int unusedRelease(Add s) { V.getAndAddRelease(s, 1); return s.y; }
    static int usedAtomic(Add s) { int k = s.a.getAndAdd(1); return s.y + k; }
    static int unusedAtomic(Add s) { s.a.getAndAdd(1); return s.y; }
    static int storeAfter(Add s) { int k = (int) V.getAndAdd(s, 1); s.y = 1; return k; }

    public static void main(String[] args) {
        int n = Integer.parseInt(args[0]); int k = 0; Add s = new Add();
        for (int i = 0; i < n; i++) {
            k += used(s) + unused(s) + usedAcquire(s) + unusedAcquire(s) + usedRelease(s) + unusedRelease(s)
                    + usedAtomic(s) + unusedAtomic(s) + storeAfter(s);
        }
        sink = k;
    }
}
