package probe.left;

import java.io.FileInputStream;
import java.io.FileOutputStream;

/** The order in which two threads use what is not theirs alone and is no field: a file, the table of interned strings. */
public class OutOrder {
    private static void both(Runnable one, Runnable other) throws Exception {
        Thread a = new Thread(one);
        Thread b = new Thread(other);
        a.start();
        b.start();
        a.join();
        b.join();
    }

    private static void append(String file, int what) {
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(what);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static Object file() throws Exception {
        String f = "/tmp/order";
        both(() -> append(f, 'a'), () -> append(f, 'b'));
        try (FileInputStream in = new FileInputStream(f)) {
            return new String(in.readAllBytes());
        }
    }

    /** What {@code intern} gives is the string of whoever was first. */
    public static Object intern() throws Exception {
        String x = new String(new char[] {'q', 'z'});
        String y = new String(new char[] {'q', 'z'});
        String[] got = new String[2];
        both(() -> got[0] = x.intern(), () -> got[1] = y.intern());
        return got[0] == x ? "a's" : "b's";
    }
}
