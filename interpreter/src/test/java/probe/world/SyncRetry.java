package probe.world;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import nz.rd.determino.guest.Outside;

/**
 * A file holds "old", stored. The program writes "new" over it and syncs; if the sync fails it syncs again until one
 * succeeds, and only then tells somebody outside. In a world where the disk may refuse a write-out ("failwrite") and
 * the power may fail ("crash"), {@link #recover} asks whether what was acknowledged is there. It need not be: the
 * second sync says all is well of bytes the disk never took (linux-failing-disk.md, the first table; rule D7).
 */
public class SyncRetry {
    static boolean retry = true;

    public static Object run() throws Exception {
        String seen = "";
        try (RandomAccessFile f = new RandomAccessFile("data", "rw")) {
            f.write("old".getBytes());
            f.getFD().sync();
            // The file's name is stored when its directory is synced.
            try (java.nio.channels.FileChannel d = java.nio.channels.FileChannel.open(java.nio.file.Path.of("."), java.nio.file.StandardOpenOption.READ)) {
                d.force(true);
            }
            // From here on the search looks at everything that can happen.
            nz.rd.determino.guest.Search.from();
            f.seek(0);
            f.write("new".getBytes());
            int failed = 0;
            while (true) {
                try {
                    f.getFD().sync();
                    break;
                } catch (IOException e) {
                    failed++;
                    seen += "sync failed (" + e.getMessage() + "), ";
                    if (!retry) {
                        return seen + "given up";
                    }
                }
            }
            Outside.tell("new is stored");
            byte[] b = new byte[3];
            f.seek(0);
            f.readFully(b);
            return seen + "sync succeeded, a reader sees " + new String(b);
        }
    }

    public static Object recover() throws Exception {
        String data = new File("data").exists() ? new String(new FileInputStream("data").readAllBytes()) : "nothing";
        return Outside.told() == 0 ? "nothing was acknowledged" : data.equals("new") ? "the acknowledged bytes are there" : "LOST: acknowledged new, the disk has " + data;
    }
}
