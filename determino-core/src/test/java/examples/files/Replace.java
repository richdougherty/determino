package examples.files;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import nz.rd.determino.Guest;

/**
 * The atomic-replace idiom on a node: write a temporary file, sync it, rename it over the old one, delete another;
 * then, by mode, sync a new file ("next") or the directory ("sync"). Started again, it reports what is there.
 */
public final class Replace {
    private Replace() {}

    static void write(File f, String text) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }

    static void syncDir(String dir) throws Exception {
        try (FileChannel d = FileChannel.open(Path.of(dir), StandardOpenOption.READ)) {
            d.force(true);
        }
    }

    public static void run(String mode) throws Exception {
        if (new File("/n1/epoch").exists()) {
            Guest.send("harness", "epoch " + Files.readString(Path.of("/n1/epoch")) + ", tmp " + new File("/n1/epoch.tmp").exists()
                    + ", junk " + new File("/n1/junk").exists());
            return;
        }
        new File("/n1").mkdirs();
        write(new File("/n1/epoch"), "1");
        write(new File("/n1/junk"), "x");
        syncDir("/n1"); // The files' names are durable.
        write(new File("/n1/epoch.tmp"), "2");
        if (!new File("/n1/epoch.tmp").renameTo(new File("/n1/epoch"))) {
            throw new IllegalStateException("rename");
        }
        if (!new File("/n1/junk").delete()) {
            throw new IllegalStateException("delete");
        }
        if (mode.equals("next")) {
            write(new File("/n1/next"), "3"); // A new file, synced: on a journaling file system that commits all before it.
        }
        if (mode.equals("sync")) {
            syncDir("/n1");
        }
        Guest.send("harness", "done");
    }
}
