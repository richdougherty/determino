package probe.io;

import java.io.File;
import java.io.FileOutputStream;
import nz.rd.determino.guest.Power;

/** A file is written and synced in a directory just made, and nothing else is synced: after a crash, is it there? */
public class NewDir {
    public static Object run() throws Exception {
        File d = new File("d");
        d.mkdir();
        File f = new File(d, "f");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write('x');
            out.getFD().sync();
        }
        Power.mayFail();
        return d.exists() ? f.exists() ? "file of " + f.length() : "directory, no file" : "no directory";
    }
}
