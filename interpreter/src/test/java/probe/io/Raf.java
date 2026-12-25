package probe.io;

import java.io.RandomAccessFile;

/** RandomAccessFile: writes at positions, a hole filled with zeros, cut and grown. */
public class Raf {
    public static Object run() throws Exception {
        try (RandomAccessFile f = new RandomAccessFile("r", "rw")) {
            f.write("hello".getBytes());
            f.seek(8);
            f.write('!');
            long length = f.length();
            f.seek(3);
            byte[] b = new byte[6];
            int n = f.read(b);
            f.setLength(2);
            f.setLength(4);
            f.seek(0);
            byte[] c = new byte[10];
            int m = f.read(c);
            return length + " " + n + java.util.Arrays.toString(b) + " " + m + java.util.Arrays.toString(java.util.Arrays.copyOf(c, m)) + " " + f.getFilePointer();
        }
    }
}
