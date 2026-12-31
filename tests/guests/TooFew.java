/**
 * What the verifier says of classes with an instruction that hasn't enough on the stack, no such local variable or no place to jump to. First `two` with
 * each instruction of one byte in the place of its `iadd`, with one or two numbers on the stack; then some by themselves.
 */
public class TooFew extends ClassLoader {
    static int two(int a, int b) {
        return a + b;
    }

    static int more(int a) {
        a += 7;
        return a;
    }

    final byte[] bytes;

    TooFew(byte[] bytes) {
        super(null);
        this.bytes = bytes;
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (!name.equals("TooFew")) throw new ClassNotFoundException(name);
        return defineClass(name, bytes, 0, bytes.length);
    }

    /** The class with other instructions, from the first of these on that stand in a row there. */
    static String says(int[] row, int... others) throws Exception {
        byte[] b = TooFew.class.getResourceAsStream("TooFew.class").readAllBytes();
        int at = 0;
        for (int k = 0; k < row.length; k++) {
            if (b[at + k] != (byte) row[k]) {
                at++;
                k = -1;
            }
        }
        for (int k = 0; k < others.length; k++) b[at + k] = (byte) others[k];
        String is = "";
        try {
            TooFew loader = new TooFew(b);
            loader.loadClass("TooFew");
            is = "is defined, ";
            Class.forName("TooFew", true, loader);
            return "is right";
        } catch (Throwable e) {
            return is + e.toString().lines().findFirst().get().replaceAll("^java.lang.", "");
        }
    }

    public static void main(String[] args) throws Exception {
        int[] two = {0x1a, 0x1b, 0x60, 0xac}, more = {0x84, 0, 7, 0x1a, 0xac};
        for (int numbers = 1; numbers <= 2; numbers++) {
            for (int op = 0x2e; op <= 0xbf; op++) {
                boolean isOneByte = op < 0x36 || op >= 0x3b && op < 0x99 && op != 0x84 || op >= 0xac && op < 0xb2 || op >= 0xbe;
                if (!isOneByte) continue;
                System.out.println(numbers + " " + Integer.toHexString(op) + " " + says(two, numbers == 1 ? 0 : 0x1a, 0x1a, op));
            }
        }
        int[][] others = {{0x1c}, {0x1a, 0x1c}, {0x1a, 0x1f}, {0x1a, 0x1e}, {0x15, 9}, {0x1a, 0x1b, 0x61, 0x1f}, {0x1a, 0x1b, 0xac, 0x1f},
            {0x1a, 0x1b, 0xfe, 0x1f}, {0x1a, 0x1b, 0x1f, 0xfe}, {0x01, 0xbf, 0x1a, 0xac}, {0x1a, 0xac, 0, 0},
            {0xa9, 1, 0x1a, 0xac}, {0xa9, 2, 0x1a, 0xac}, {0xca}, {0xc4, 0x15, 0, 9}, {0xc4, 0x36, 0, 1}, {0xc4, 0xa9, 0, 2}, {0xc4, 0xa9, 0, 1},
            {0x1a, 0xa7, 0x40, 0}, {0x1a, 0xa7, 0, 1}, {0x1a, 0x99, 0x80, 0}, {0x1a, 0x99, 0, 2}, {0xa8, 0, 3, 0xac}, {0xc4, 0x60, 0x1a, 0xac},
            {0x1a, 0x1b, 0x60, 0x10}, {0x1a, 0x1b, 0x60, 0xc4}, {0x1a, 0x1b, 0x60, 0x1b}};
        for (int[] o : others) System.out.println(says(two, o));
        for (int[] o : new int[][] {{0x84, 1}, {0x84, 200}, {0x16, 0, 0x88}}) System.out.println(says(more, o));
    }
}
