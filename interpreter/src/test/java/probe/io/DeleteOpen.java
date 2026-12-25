package probe.io;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/** A file is deleted while a stream has it open: allowed on POSIX systems (and the stream still reads it), refused on Windows. */
public class DeleteOpen {
    public static Object run() throws Exception {
        File f = new File("f");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write("data".getBytes());
        }
        String s;
        try (FileInputStream in = new FileInputStream(f)) {
            s = "deleted while open: " + f.delete() + ", exists: " + f.exists() + ", renamed while open: " + f.renameTo(new File("g"));
            s += ", still read: " + new String(in.readAllBytes());
        }
        return s + ", deleted after close: " + (f.delete() || new File("g").delete());
    }
}
