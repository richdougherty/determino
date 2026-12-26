import java.lang.invoke.*;
import java.util.concurrent.atomic.*;
/** One access, fence or idiom per method, to read C2's machine code for each. */
public class Access {
    int x, y; volatile int v; static int sink; static Holder published;
    static final VarHandle X; static { try { X = MethodHandles.lookup().findVarHandle(Access.class, "x", int.class); } catch (Exception e) { throw new Error(e); } }

    static int vhGet(Access s) { return (int) X.get(s); }
    static void vhSet(Access s, int n) { X.set(s, n); }
    static int vhGetOpaque(Access s) { return (int) X.getOpaque(s); }
    static void vhSetOpaque(Access s, int n) { X.setOpaque(s, n); }
    static int vhGetAcquire(Access s) { return (int) X.getAcquire(s); }
    static void vhSetRelease(Access s, int n) { X.setRelease(s, n); }
    static int vhGetVolatile(Access s) { return (int) X.getVolatile(s); }
    static void vhSetVolatile(Access s, int n) { X.setVolatile(s, n); }
    static int volRead(Access s) { return s.v; }
    static void volWrite(Access s, int n) { s.v = n; }
    static boolean vhCompareAndSet(Access s, int n) { return X.compareAndSet(s, n, n + 1); }
    static int vhCompareAndExchange(Access s, int n) { return (int) X.compareAndExchange(s, n, n + 1); }
    static int vhCompareAndExchangeAcquire(Access s, int n) { return (int) X.compareAndExchangeAcquire(s, n, n + 1); }
    static int vhCompareAndExchangeRelease(Access s, int n) { return (int) X.compareAndExchangeRelease(s, n, n + 1); }
    static boolean vhWeakCompareAndSetPlain(Access s, int n) { return X.weakCompareAndSetPlain(s, n, n + 1); }
    static boolean vhWeakCompareAndSet(Access s, int n) { return X.weakCompareAndSet(s, n, n + 1); }
    static int vhGetAndSet(Access s, int n) { return (int) X.getAndSet(s, n); }
    static int vhGetAndSetAcquire(Access s, int n) { return (int) X.getAndSetAcquire(s, n); }
    static int vhGetAndSetRelease(Access s, int n) { return (int) X.getAndSetRelease(s, n); }
    static int vhGetAndAdd(Access s, int n) { return (int) X.getAndAdd(s, n); }
    static int vhGetAndBitwiseOr(Access s, int n) { return (int) X.getAndBitwiseOr(s, n); }

    static int aiGet(AtomicInteger a) { return a.get(); }
    static void aiSet(AtomicInteger a, int n) { a.set(n); }
    static int aiGetPlain(AtomicInteger a) { return a.getPlain(); }
    static void aiSetPlain(AtomicInteger a, int n) { a.setPlain(n); }
    static int aiGetOpaque(AtomicInteger a) { return a.getOpaque(); }
    static void aiSetOpaque(AtomicInteger a, int n) { a.setOpaque(n); }
    static int aiGetAcquire(AtomicInteger a) { return a.getAcquire(); }
    static void aiSetRelease(AtomicInteger a, int n) { a.setRelease(n); }
    static void aiLazySet(AtomicInteger a, int n) { a.lazySet(n); }
    static boolean aiCompareAndSet(AtomicInteger a, int n) { return a.compareAndSet(n, n + 1); }
    static int aiCompareAndExchange(AtomicInteger a, int n) { return a.compareAndExchange(n, n + 1); }
    static int aiCompareAndExchangeAcquire(AtomicInteger a, int n) { return a.compareAndExchangeAcquire(n, n + 1); }
    static int aiCompareAndExchangeRelease(AtomicInteger a, int n) { return a.compareAndExchangeRelease(n, n + 1); }
    static boolean aiWeakCompareAndSetPlain(AtomicInteger a, int n) { return a.weakCompareAndSetPlain(n, n + 1); }
    static boolean aiWeakCompareAndSetVolatile(AtomicInteger a, int n) { return a.weakCompareAndSetVolatile(n, n + 1); }
    static int aiGetAndSet(AtomicInteger a, int n) { return a.getAndSet(n); }
    static int aiGetAndAdd(AtomicInteger a, int n) { return a.getAndAdd(n); }

    static int fullFenceBetween(Access s) { s.x = 1; VarHandle.fullFence(); return s.y; }
    static int acquireFenceBetween(Access s) { s.x = 1; VarHandle.acquireFence(); return s.y; }
    static int releaseFenceBetween(Access s) { s.x = 1; VarHandle.releaseFence(); return s.y; }
    static int loadLoadFenceBetween(Access s) { s.x = 1; VarHandle.loadLoadFence(); return s.y; }
    static int storeStoreFenceBetween(Access s) { s.x = 1; VarHandle.storeStoreFence(); return s.y; }
    static void syncIncrement(Access o) { synchronized (o) { o.x++; } }
    static void publishFinal(int n) { published = new Holder(n); }

    public static void main(String[] args) { int k = 0; int n = Integer.parseInt(args[0]);
        for (int i = 0; i < n; i++) {
            Access s = new Access(); AtomicInteger a = new AtomicInteger(); int e = i & 1;
            vhSet(s, i); vhSetOpaque(s, i); vhSetRelease(s, i); vhSetVolatile(s, i); volWrite(s, i);
            k += vhGet(s) + vhGetOpaque(s) + vhGetAcquire(s) + vhGetVolatile(s) + volRead(s);
            if (vhCompareAndSet(s, e)) k++; if (vhWeakCompareAndSetPlain(s, e)) k++; if (vhWeakCompareAndSet(s, e)) k++;
            k += vhCompareAndExchange(s, e) + vhCompareAndExchangeAcquire(s, e) + vhCompareAndExchangeRelease(s, e);
            k += vhGetAndSet(s, i) + vhGetAndSetAcquire(s, i) + vhGetAndSetRelease(s, i) + vhGetAndAdd(s, i) + vhGetAndBitwiseOr(s, i);
            aiSet(a, e); aiSetPlain(a, e); aiSetOpaque(a, e); aiSetRelease(a, e); aiLazySet(a, e);
            k += aiGet(a) + aiGetPlain(a) + aiGetOpaque(a) + aiGetAcquire(a);
            if (aiCompareAndSet(a, e)) k++; if (aiWeakCompareAndSetPlain(a, e)) k++; if (aiWeakCompareAndSetVolatile(a, e)) k++;
            k += aiCompareAndExchange(a, e) + aiCompareAndExchangeAcquire(a, e) + aiCompareAndExchangeRelease(a, e) + aiGetAndSet(a, i) + aiGetAndAdd(a, i);
            k += fullFenceBetween(s) + acquireFenceBetween(s) + releaseFenceBetween(s) + loadLoadFenceBetween(s) + storeStoreFenceBetween(s);
            syncIncrement(s); publishFinal(i);
        }
        sink = k; System.out.println("ran " + n); }
}
class Holder { final int f; Holder(int n) { f = n; } }
