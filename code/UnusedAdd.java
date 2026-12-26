import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
/** A volatile atomic update whose result nobody uses, then a plain load. Does the update's read still come before the load? */
public class UnusedAdd {
    int y; volatile int v; static int sink; final AtomicInteger a = new AtomicInteger(); final AtomicLong l = new AtomicLong();
    static final VarHandle V;
    static { try { V = MethodHandles.lookup().findVarHandle(UnusedAdd.class, "v", int.class); } catch (Exception e) { throw new Error(e); } }
    /** The shape in question. */
    static int unusedAdd(UnusedAdd s) { s.a.getAndAdd(1); return s.y; }
    /** For comparison: the result is used. */
    static int usedAdd(UnusedAdd s) { int k = s.a.getAndAdd(1); return s.y + k; }
    static int unusedIncrement(UnusedAdd s) { s.a.incrementAndGet(); return s.y; }
    static int unusedAddLong(UnusedAdd s) { s.l.getAndAdd(1); return s.y; }
    static int unusedAddHandle(UnusedAdd s) { V.getAndAdd(s, 1); return s.y; }
    /** The same question of an exchange. */
    static int unusedSet(UnusedAdd s) { s.a.getAndSet(1); return s.y; }
    static int usedSet(UnusedAdd s) { int k = s.a.getAndSet(1); return s.y + k; }
    public static void main(String[] args) { int n = Integer.parseInt(args[0]); int k = 0;
        for (int i = 0; i < n; i++) { UnusedAdd s = new UnusedAdd(); k += unusedAdd(s) + usedAdd(s) + unusedIncrement(s) + unusedAddLong(s) + unusedAddHandle(s) + unusedSet(s) + usedSet(s); }
        sink = k; System.out.println("ran " + n); }
}
