/** Loops, arrays, neighbouring bytes, and loads after a constructor and a monitor. */
public class Rest {
    int x, y; final int f; static int sink;
    Rest(int v) { f = v; }
    Rest(int v, boolean b) { x = v; f = v; }
    /** The loop's only store to x, a fixed value. */
    static void storeFixedInLoop(Rest s, int n) { for (int i = 0; i < n; i++) { s.x = 7; } }
    /** The loop's only store to x, the turn's value: only the last matters. */
    static void storeLastInLoop(Rest s, int n) { for (int i = 0; i < n; i++) { s.x = i; } }
    /** Y is read in the loop from another object that may be the same. */
    static int storeInLoopWithRead(Rest s, Rest t, int n) { int k = 0; for (int i = 0; i < n; i++) { s.x = i; k += t.x; } return k; }
    /** A loop C2 may vectorise. */
    static void addArrays(int[] a, int[] b) { for (int i = 0; i < a.length; i++) { a[i] = a[i] + b[i]; } }
    /** Copying within one array, three ahead. */
    static void shift(int[] a) { for (int i = 0; i < a.length - 3; i++) { a[i + 3] = a[i] + 1; } }
    /** Four neighbouring byte stores of constants. */
    static void fourBytes(byte[] a) { a[0] = 1; a[1] = 2; a[2] = 3; a[3] = 4; }
    /** The four bytes of one int. */
    static void intToBytes(byte[] a, int v) { a[0] = (byte) v; a[1] = (byte) (v >> 8); a[2] = (byte) (v >> 16); a[3] = (byte) (v >> 24); }
    /** Backwards. */
    static void fourBytesDown(byte[] a) { a[3] = 4; a[2] = 3; a[1] = 2; a[0] = 1; }
    /** A fill. */
    static void fill(int[] a, int v) { for (int i = 0; i < a.length; i++) { a[i] = v; } }
    /** Nothing in the loop. */
    static int emptyLoop(int n) { int k = 0; for (int i = 0; i < n; i++) { k++; } return k; }
    /** A loop that reads a plain field and does nothing with it. */
    static void loopReadingOnly(Rest s, int n) { for (int i = 0; i < n; i++) { int r = s.x; } }
    /** A load of x after a constructor that stored x and a final. */
    static int afterConstructor(int v) { Rest r = new Rest(v, true); sink = 1; return r.x; }
    /** A load after a monitor's exit of what was stored inside. */
    static int afterExit(Rest s) { synchronized (s) { s.x = 5; } return s.x; }
    public static void main(String[] args) { int n = Integer.parseInt(args[0]); int k = 0; int[] a = new int[100], b = new int[100]; byte[] by = new byte[8];
        for (int i = 0; i < n; i++) { Rest s = new Rest(i), t = new Rest(i); storeFixedInLoop(s, 50); storeLastInLoop(s, 50); k += storeInLoopWithRead(s, (i & 1) == 0 ? s : t, 50);
            addArrays(a, b); shift(a); fourBytes(by); intToBytes(by, i); fourBytesDown(by); fill(a, i); k += emptyLoop(i & 63); loopReadingOnly(s, 50); k += afterConstructor(i) + afterExit(s); }
        sink = k; System.out.println("ran " + n); }
}
