/**
 * What of a thread's reads survives when it changes between compiled code and the interpreter.
 * Another thread raises s.a without end, so every read says when it was made.
 */
public class Tiers {
    static class S { int a, b; volatile int v; }
    static volatile boolean end;
    static int sink;

    /** r is used by a branch that no call took before: compiled code needs it for the interpreter alone. t is read later. Returns t - r where that branch is taken. */
    static int usedByTheRareArm(S s, int k) { int r = s.a; int t = s.b; if (k == -1) { return t - r; } return t; }

    /** The interpreter's read of a, then a loop in which compiled code takes over; the local's value has to last. */
    static int beforeTheLoop(S s, int n) { int r = s.a; int t = 0; for (int i = 0; i < n; i++) { t += i ^ (t >>> 3); } sink = t; return s.a - r; }

    public static void main(String[] args) throws Exception {
        int n = Integer.parseInt(args[0]); S s = new S();
        Thread w = new Thread(() -> { while (!end) { int k = s.a + 1; s.a = k; java.lang.invoke.VarHandle.fullFence(); s.b = k; } });
        w.start();
        int t = 0;
        for (int i = 0; i < n; i++) { t += usedByTheRareArm(s, i); }
        sink = t;
        System.out.println("b - a where the arm is taken for the first time: " + usedByTheRareArm(s, -1) + " (a is written first and read first: above 0 needs a's read first, below 0 lets it come later)");
        System.out.println("a read again behind the loop, less the local: " + beforeTheLoop(s, 200_000_000));
        end = true; w.join();
    }
}
