package probe.io;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * While a stream has a file open: is another file renamed onto its name, and is its directory renamed? Both on
 * POSIX systems, neither on Windows (mac-windows.md section 1, rows "File.renameTo another onto it" and "Files.move
 * of its directory").
 */
public class OpenReplace {
    public static Object run() throws Exception {
        new File("d").mkdir();
        write("d/f", "old");
        write("g", "new");
        String s;
        try (FileInputStream in = new FileInputStream("d/f")) {
            s = "another renamed onto it: " + new File("g").renameTo(new File("d/f"));
            s += ", its directory renamed: " + new File("d").renameTo(new File("e"));
            s += ", still read: " + new String(in.readAllBytes());
        }
        return s + ", then the name has: " + new String(new FileInputStream(new File("e").exists() ? "e/f" : "d/f").readAllBytes());
    }

    private static void write(String name, String content) throws Exception {
        try (FileOutputStream out = new FileOutputStream(name)) {
            out.write(content.getBytes());
        }
    }
}
