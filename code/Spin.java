import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** A loop that waits for a flag, read plainly, opaquely, with acquire and as a volatile, each with a bound. */
public class Spin {
    int flag; volatile int vflag; static int sink;
    static final VarHandle F;
    static { try { F = MethodHandles.lookup().findVarHandle(Spin.class, "flag", int.class); } catch (Exception e) { throw new Error(e); } }

    static int plain(Spin s) { int n = 0; while (s.flag == 0 && n < 1000) { n++; } return n; }
    static int opaque(Spin s) { int n = 0; while ((int) F.getOpaque(s) == 0 && n < 1000) { n++; } return n; }
    static int acquire(Spin s) { int n = 0; while ((int) F.getAcquire(s) == 0 && n < 1000) { n++; } return n; }
    static int vol(Spin s) { int n = 0; while (s.vflag == 0 && n < 1000) { n++; } return n; }
    static int plainSpinWait(Spin s) { int n = 0; while (s.flag == 0 && n < 1000) { Thread.onSpinWait(); n++; } return n; }

    public static void main(String[] args) {
        int n = Integer.parseInt(args[0]); int k = 0; Spin s = new Spin();
        for (int i = 0; i < n; i++) {
            // Each loop has a bound, so that the program ends whatever the compiler makes of the read; in every fourth call it runs.
            s.flag = i % 4 == 0 ? 0 : 1; s.vflag = s.flag;
            k += plain(s) + opaque(s) + acquire(s) + vol(s) + plainSpinWait(s);
        }
        sink = k;
    }
}
