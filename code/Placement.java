/**
 * How far from its place in the program C2 puts a plain store: past a branch, past a loop, into an arm.
 * The listings come of tools/listings.sh; run with "race" as a second argument, another thread watches storeBeforeLoop's store.
 */
public class Placement {
    static class S { int a, b, c, d; volatile int v; }
    static final int[] ARR = new int[1 << 12];

    /** The store's state is used by the return alone, so its latest place is where the arms have met. */
    static int storeBeforeBranch(S s, int k) { s.a = k; int r; if (k > 7) { r = s.b * 3; } else { r = s.c + k; } return r; }

    /** The same with a store to another field in one arm. */
    static void storeBeforeStoreInArm(S s, int k) { s.a = k; if (k > 7) { s.b = 1; } }

    /** One arm stores the same field again. */
    static void overwrittenInArm(S s, int k) { s.a = 1; if (k > 7) { s.a = 2; } }

    /** A store before a loop that only reads, and in which nothing can fail. */
    static int storeBeforeLoop(S s, int[] x, int n) { s.a = n; int t = 0; for (int i = 0; i < n; i++) { t += ARR[i & 4095] ^ i; } return t; }

    /** A store after such a loop. */
    static int storeAfterLoop(S s, int[] x, int n) { int t = 0; for (int i = 0; i < n; i++) { t += ARR[i & 4095] ^ i; } s.a = n; return t; }

    /** A load before a loop, used behind it. */
    static int loadBeforeLoop(S s, int[] x, int n) { int r = s.a, t = 0; for (int i = 0; i < n; i++) { t += ARR[i & 4095] ^ i; } return t * 31 + r; }

    /** A load behind a loop. */
    static int loadAfterLoop(S s, int[] x, int n) { int t = 0; for (int i = 0; i < n; i++) { t += ARR[i & 4095] ^ i; } return t * 31 + s.a; }

    /** A volatile load by bytecode behind a loop. */
    static int volatileAfterLoop(S s, int[] x, int n) { int t = 0; for (int i = 0; i < n; i++) { t += ARR[i & 4095] ^ i; } return t * 31 + s.v; }

    static volatile int sink;

    public static void main(String[] args) throws Exception {
        int n = Integer.parseInt(args[0]); S s = new S(); int t = 0;
        for (int i = 0; i < n; i++) {
            t += storeBeforeBranch(s, i & 15); storeBeforeStoreInArm(s, i & 15); overwrittenInArm(s, i & 15);
            t += storeBeforeLoop(s, ARR, 100); t += storeAfterLoop(s, ARR, 100); t += loadBeforeLoop(s, ARR, 100); t += loadAfterLoop(s, ARR, 100);
            t += volatileAfterLoop(s, ARR, 100);
        }
        sink = t;
        if (args.length > 1) {
            for (int turns : new int[] {1_000_000, 100_000_000, 1_000_000_000}) {
                S q = new S(); long[] at = new long[2];
                Thread w = new Thread(() -> { at[0] = System.nanoTime(); sink = storeBeforeLoop(q, ARR, turns); at[1] = System.nanoTime(); });
                w.start();
                while ((int) A.getVolatile(q) == 0) { }
                long seen = System.nanoTime(); w.join();
                System.out.printf("a loop of %,d turns took %,d us; the store before it was seen after %,d us%n", turns, (at[1] - at[0]) / 1000, (seen - at[0]) / 1000);
            }
        }
    }
    static final java.lang.invoke.VarHandle A;
    static { try { A = java.lang.invoke.MethodHandles.lookup().findVarHandle(S.class, "a", int.class); } catch (Exception e) { throw new Error(e); } }
}
