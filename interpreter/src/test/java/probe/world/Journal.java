package probe.world;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import nz.rd.determino.guest.Outside;

/**
 * A journal: each record is appended as a length and its bytes, synced, and only then acknowledged to somebody outside.
 * The power may fail at any point (run it in a world with "crash"). After it, {@link #recover} counts the whole records
 * in the file: every acknowledged one must be there.
 */
public class Journal {
    static boolean syncRecords = true;
    static boolean syncName = true;

    public static Object run() throws Exception {
        try (FileOutputStream out = new FileOutputStream("journal", true)) {
            if (syncName && !System.getProperty("os.name").startsWith("Windows")) {
                // The file's name is in the directory, and that is stored only when the directory is synced.
                try (FileChannel d = FileChannel.open(Path.of("."), StandardOpenOption.READ)) {
                    d.force(true);
                }
            }
            for (int i = 1; i <= 2; i++) {
                byte[] record = ("record" + i).getBytes();
                out.write(record.length);
                out.write(record);
                if (syncRecords) {
                    out.getFD().sync();
                }
                Outside.tell("stored " + i);
            }
        }
        return "no crash";
    }

    public static Object recover() throws Exception {
        int whole = 0;
        if (new File("journal").exists()) {
            try (FileInputStream in = new FileInputStream("journal")) {
                byte[] all = in.readAllBytes();
                for (int at = 0; at < all.length && at + 1 + all[at] <= all.length; at += 1 + all[at]) {
                    whole++;
                }
            }
        }
        int acknowledged = Outside.told();
        return whole >= acknowledged ? "nothing acknowledged is lost" : "LOST: " + acknowledged + " acknowledged, " + whole + " in the journal";
    }
}
