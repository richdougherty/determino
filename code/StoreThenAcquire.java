import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** A plain store of one field, then an atomic on another in acquire mode (and in the other modes, to compare). */
public class StoreThenAcquire {
    int x; int y; static int sink;
    static final VarHandle Y;
    static { try { Y = MethodHandles.lookup().findVarHandle(StoreThenAcquire.class, "y", int.class); } catch (Exception e) { throw new Error(e); } }

    static int caeAcquire(StoreThenAcquire s) { s.x = 1; return (int) Y.compareAndExchangeAcquire(s, 0, 1); }
    static int gasAcquire(StoreThenAcquire s) { s.x = 1; return (int) Y.getAndSetAcquire(s, 1); }
    static int gaaAcquire(StoreThenAcquire s) { s.x = 1; return (int) Y.getAndAddAcquire(s, 1); }
    static boolean weakAcquire(StoreThenAcquire s) { s.x = 1; return Y.weakCompareAndSetAcquire(s, 0, 1); }
    static boolean weakPlain(StoreThenAcquire s) { s.x = 1; return Y.weakCompareAndSetPlain(s, 0, 1); }
    static int caeRelease(StoreThenAcquire s) { s.x = 1; return (int) Y.compareAndExchangeRelease(s, 0, 1); }
    static int caeVolatile(StoreThenAcquire s) { s.x = 1; return (int) Y.compareAndExchange(s, 0, 1); }

    public static void main(String[] args) {
        int n = Integer.parseInt(args[0]); int k = 0; StoreThenAcquire s = new StoreThenAcquire();
        for (int i = 0; i < n; i++) {
            s.y = i & 1;
            k += caeAcquire(s) + gasAcquire(s) + gaaAcquire(s) + (weakAcquire(s) ? 1 : 0) + (weakPlain(s) ? 1 : 0) + caeRelease(s) + caeVolatile(s);
        }
        sink = k;
    }
}
