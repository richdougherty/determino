import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
/** A volatile store, a volatile load whose value nobody uses, a plain load. Is anything left between the store and the plain load? */
public class Unused {
    int y; volatile int v1, v2; int p; static int sink; final AtomicInteger a = new AtomicInteger();
    static final VarHandle P;
    static { try { P = MethodHandles.lookup().findVarHandle(Unused.class, "p", int.class); } catch (Exception e) { throw new Error(e); } }
    /** The shape in question. */
    static int storeUnusedLoad(Unused s) { s.v1 = 1; int ignored = s.v2; return s.y; }
    /** For comparison: the value is used. */
    static int storeUsedLoad(Unused s) { s.v1 = 1; int used = s.v2; return s.y + used; }
    /** For comparison: no volatile load at all (Java allows the plain load to go first). */
    static int storeLoad(Unused s) { s.v1 = 1; return s.y; }
    /** The same with an AtomicInteger's get. */
    static int storeUnusedGet(Unused s) { s.v1 = 1; s.a.get(); return s.y; }
    /** The same with a VarHandle's getVolatile of a plain field. */
    static int storeUnusedGetVolatile(Unused s) { s.v1 = 1; int ignored = (int) P.getVolatile(s); return s.y; }
    /** A plain store, an unused volatile load, a plain load: nothing owed by Java (no volatile store in this thread). */
    static int plainStoreUnusedLoad(Unused s) { s.p = 1; int ignored = s.v2; return s.y; }
    public static void main(String[] args) { int n = Integer.parseInt(args[0]); int k = 0;
        for (int i = 0; i < n; i++) { Unused s = new Unused(); k += storeUnusedLoad(s) + storeUsedLoad(s) + storeLoad(s) + storeUnusedGet(s) + storeUnusedGetVolatile(s) + plainStoreUnusedLoad(s); }
        sink = k; System.out.println("ran " + n); }
}
