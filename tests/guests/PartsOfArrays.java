import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ObjectStreamClass;
import java.io.RandomAccessFile;
import java.io.Serializable;

/** Parts of arrays that aren't there, given to files; and a serial number, whose search initializes the class. */
public class PartsOfArrays {
    static class Fails implements Serializable {
        static int x = Integer.parseInt("none");
    }

    static class Speaks implements Serializable {
        static {
            System.out.println("Speaks begins");
        }
    }

    interface Code {
        Object run() throws Throwable;
    }

    static void shows(String what, Code c) {
        try {
            System.out.println(what + ": " + c.run());
        } catch (NullPointerException e) {
            // OpenJ9 has a message for those of the JDK's native methods.
            System.out.println(what + ": " + e.getClass());
        } catch (Throwable e) {
            System.out.println(what + ": " + e);
        }
    }

    public static void main(String[] args) throws Exception {
        File f = File.createTempFile("bytes", null);
        FileOutputStream out = new FileOutputStream(f);
        FileInputStream in = new FileInputStream(f);
        RandomAccessFile both = new RandomAccessFile(f, "rw");
        byte[] four = new byte[4];
        int[][] parts = {{0, 4}, {4, 0}, {5, 0}, {-1, 0}, {-1, 2}, {0, 5}, {1, 4}, {0, -1}, {2, Integer.MAX_VALUE},
            {Integer.MAX_VALUE, 1}, {0, Integer.MIN_VALUE}, {1, 3}};
        for (byte[] bytes : new byte[][] {four, null}) {
            for (int[] p : parts) {
                String what = (bytes == null ? "null" : "four") + " from " + p[0] + ", " + p[1];
                shows(what + ", written", () -> {
                    out.write(bytes, p[0], p[1]);
                    return "";
                });
                shows(what + ", read", () -> in.read(bytes, p[0], p[1]));
                shows(what + ", written in both", () -> {
                    both.write(bytes, p[0], p[1]);
                    return "";
                });
                shows(what + ", read in both", () -> both.read(bytes, p[0], p[1]));
            }
        }
        shows("write(null)", () -> {
            out.write(null);
            return "";
        });
        shows("read(null)", () -> in.read(null));
        in.close();
        out.close();
        shows("closed, none", () -> in.read(four, 0, 0));
        shows("closed, outside", () -> in.read(four, 0, 5));
        shows("closed", () -> in.read(four, 0, 1));
        shows("closed, written none", () -> {
            out.write(four, 0, 0);
            return "";
        });
        both.close();
        f.delete();

        shows("Speaks", () -> ObjectStreamClass.lookup(Speaks.class).getSerialVersionUID() != 0);
        shows("Fails", () -> ObjectStreamClass.lookup(Fails.class).getSerialVersionUID() != 0);
        shows("Fails again", () -> ObjectStreamClass.lookup(Fails.class).getSerialVersionUID() != 0);
    }
}
