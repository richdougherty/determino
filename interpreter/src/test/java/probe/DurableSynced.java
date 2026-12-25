package probe;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import nz.rd.determino.guest.Power;

/** "A" is written and synced, "B" only written; then the power may fail. What is in the file afterwards? */
public class DurableSynced {
    static boolean syncB = true;

    public static Object run() throws Exception {
        File f = new File("log");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write('A');
            out.getFD().sync();
            out.write('B');
            if (syncB) {
                out.getFD().sync();
            }
            Power.mayFail();
        }
        if (!f.exists()) {
            return "no file";
        }
        try (FileInputStream in = new FileInputStream(f)) {
            return "[" + new String(in.readAllBytes()) + "] " + f.length();
        }
    }
}
