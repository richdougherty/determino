package probe.io;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/** Directories through java.io.File: made, listed, a file renamed inside, removed only when empty. */
public class Dirs {
    public static Object run() throws Exception {
        StringBuilder s = new StringBuilder();
        File d = new File("d");
        s.append(d.mkdir()).append(d.mkdir()).append(d.isDirectory());
        try (FileOutputStream out = new FileOutputStream(new File(d, "a"))) {
            out.write("xyz".getBytes());
        }
        s.append(' ').append(new File(d, "b").createNewFile()).append(new File(d, "b").createNewFile());
        s.append(' ').append(Arrays.toString(d.list()));
        s.append(' ').append(new File(d, "a").renameTo(new File(d, "c"))).append(Arrays.toString(d.list()));
        s.append(' ').append(new File(d, "c").length()).append(new File(d, "c").lastModified() > 1_700_000_000_000L);
        s.append(' ').append(d.delete());
        s.append(new File(d, "b").delete()).append(new File(d, "c").delete()).append(d.delete()).append(d.exists());
        s.append(' ').append(new File("no/such").mkdir()).append(new File("x/../d2").mkdirs()).append(new File("d2").getAbsolutePath());
        return s.toString();
    }
}
