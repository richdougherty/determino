package probe.io;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import nz.rd.determino.guest.Power;

/**
 * Replacing a file with java.io alone, as a program for every system would: write a temporary file, sync it, rename
 * it over; where the rename won't replace (Windows), delete the old one first. Then the power may fail.
 */
public class ReplaceIo {
    public static Object run() throws Exception {
        File cfg = new File("cfg");
        File tmp = new File("cfg.tmp");
        try (FileOutputStream out = new FileOutputStream(cfg)) {
            out.write("old".getBytes());
            out.getFD().sync();
        }
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write("new".getBytes());
            out.getFD().sync();
        }
        Power.mayFail(); // what is certainly stored by now differs by file system: so the cases below start from more than one state
        String how = "renamed over";
        if (!tmp.renameTo(cfg)) {
            how = "deleted, renamed";
            cfg.delete();
            tmp.renameTo(cfg);
        }
        boolean failed = Power.mayFail();
        if (!cfg.exists()) {
            return how + ": no file";
        }
        try (FileInputStream in = new FileInputStream(cfg)) {
            return how + ": [" + new String(in.readAllBytes()) + "]" + (failed ? "" : " (no crash)");
        }
    }
}
