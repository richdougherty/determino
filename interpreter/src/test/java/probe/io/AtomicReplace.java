package probe.io;

import java.io.FileOutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import nz.rd.determino.guest.Power;

/**
 * Replacing a file's content so that a crash leaves the old or the new, never something between: write a temporary
 * file, sync it, rename it over the file, sync the directory. The power may fail after any step. With
 * {@code careful} false the two syncs are left out, and the file may be found empty or in part.
 */
public class AtomicReplace {
    static boolean careful = true;

    public static Object run() throws Exception {
        Path cfg = Path.of("cfg");
        Path tmp = Path.of("cfg.tmp");
        // The old content, safely there: this part is always done with care.
        try (FileOutputStream out = new FileOutputStream("cfg")) {
            out.write("old".getBytes());
            out.getChannel().force(true);
        }
        syncDirectory();

        try (FileOutputStream out = new FileOutputStream("cfg.tmp")) {
            out.write("ne".getBytes());
            if (Power.mayFail()) {
                return read(cfg);
            }
            out.write("w".getBytes());
            if (careful) {
                out.getChannel().force(true);
            }
        }
        if (Power.mayFail()) {
            return read(cfg);
        }
        Files.move(tmp, cfg, StandardCopyOption.ATOMIC_MOVE);
        if (Power.mayFail()) {
            return read(cfg);
        }
        if (careful) {
            syncDirectory();
        }
        if (Power.mayFail()) {
            return read(cfg);
        }
        return "no crash: " + read(cfg);
    }

    static void syncDirectory() throws Exception {
        try (FileChannel d = FileChannel.open(Path.of("."), StandardOpenOption.READ)) {
            d.force(true);
        }
    }

    static String read(Path p) throws Exception {
        return Files.exists(p) ? "[" + Files.readString(p) + "]" : "no file";
    }
}
