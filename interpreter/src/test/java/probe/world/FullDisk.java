package probe.world;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * A file is replaced by writing a new one beside it and renaming that over it, in a world where the disk may fill up
 * at any point ("fulldisk"). The careful program stops at a refused write and the old file stays whole; the careless
 * one ignores it, renames, and the name holds an empty file (linux-failing-disk.md, "A full disk").
 */
public class FullDisk {
    static boolean careful = true;

    public static Object run() throws Exception {
        try (FileOutputStream out = new FileOutputStream("data")) {
            out.write("old".getBytes());
        }
        nz.rd.determino.guest.Search.from();
        String told = "";
        try (FileOutputStream out = new FileOutputStream("data.tmp")) {
            try {
                out.write("new".getBytes());
            } catch (IOException e) {
                told = "write: " + e.getMessage() + ", ";
                if (careful) {
                    return told + "data has " + content();
                }
            }
            try {
                out.getFD().sync();
            } catch (IOException e) {
                told += "sync: " + e.getMessage() + ", ";
            }
        }
        new File("data.tmp").renameTo(new File("data"));
        return told + "renamed, data has " + content();
    }

    private static String content() throws IOException {
        try (FileInputStream in = new FileInputStream("data")) {
            String s = new String(in.readAllBytes());
            return s.isEmpty() ? "nothing" : s;
        }
    }
}
