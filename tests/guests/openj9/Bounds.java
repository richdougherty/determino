/** What an exception says of an index, thrown by the interpreter, and then by compiled code. */
public class Bounds {
    static int gets(int[] a, int i) {
        return a[i];
    }

    static void puts(long[] a, int i) {
        a[i] = 1;
    }

    static void copies(byte[] a, int i) {
        System.arraycopy(a, 0, a, i, 2);
    }

    static char at(String s, int i) {
        return s.charAt(i);
    }

    static void tells(Runnable r) {
        try {
            r.run();
        } catch (IndexOutOfBoundsException e) {
            System.out.println("  " + e.getMessage() + ", line " + e.getStackTrace()[e.getStackTrace().length - 4].getLineNumber());
        }
    }

    static void again(String how) {
        System.out.println(how);
        tells(() -> gets(new int[3], 3));
        tells(() -> puts(new long[3], -1));
        tells(() -> copies(new byte[3], 2));
        tells(() -> at("abc", 3));
    }

    public static void main(String[] args) {
        again("interpreted");
        again("compiled");
    }
}
