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
 * The atomic-replace idiom (write a temp file, sync it, rename it over the old one), then a crash. With
 * Sandbox.Builder.directorySync the rename survives only if the directory was synced ("sync" argument) or the
 * scheduler says its journal got there; a delete likewise.
 */
public class CrashRename {
    static void write(File f, String text) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }

    public static void main(String[] args) throws Exception {
        boolean syncDir = args.length > 0 && args[0].equals("sync");
        Thread t = new Thread(() -> {
            Guest.setHost("n1");
            try {
                new File("/n1").mkdirs();
                write(new File("/n1/epoch"), "1");
                write(new File("/n1/junk"), "x");
                try (FileChannel d = FileChannel.open(Path.of("/n1"), StandardOpenOption.READ)) {
                    d.force(true); // the files' names are durable
                }
                write(new File("/n1/epoch.tmp"), "2");
                if (!new File("/n1/epoch.tmp").renameTo(new File("/n1/epoch"))) throw new IllegalStateException("rename");
                if (!new File("/n1/junk").delete()) throw new IllegalStateException("delete");
                if (args.length > 0 && args[0].equals("next")) {
                    write(new File("/n1/next"), "3"); // a new file, synced: on a journaling filesystem that commits all before it
                }
                if (syncDir) {
                    try (FileChannel d = FileChannel.open(Path.of("/n1"), StandardOpenOption.READ)) {
                        d.force(true);
                    }
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "writer");
        t.start();
        t.join();
        if (args.length > 0 && args[0].equals("otherhost")) {
            // another machine syncs a new file on its own disk: n1's journal isn't its business
            Thread o = new Thread(() -> {
                Guest.setHost("n2");
                try {
                    new File("/n2").mkdirs();
                    write(new File("/n2/log"), "a");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, "other-writer");
            o.start();
            o.join();
        }
        Guest.setHost("other");
        Guest.powerOff("n1", "/n1");
        String epoch = new String(Files.readAllBytes(Path.of("/n1/epoch")), StandardCharsets.UTF_8);
        System.out.println("epoch " + epoch + ", tmp " + new File("/n1/epoch.tmp").exists() + ", junk " + new File("/n1/junk").exists()
                + (new File("/n1/next").exists() ? ", next" : ""));
    }
}
