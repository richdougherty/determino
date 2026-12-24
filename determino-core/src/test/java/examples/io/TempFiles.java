package examples.io;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;

/** Temporary files made by {@code java.io.File}. */
public final class TempFiles {
    private TempFiles() {}

    public static String run() throws IOException {
        File plain = File.createTempFile("abc", ".x");
        File usual = File.createTempFile("abc", null);
        File dir = Files.createTempDirectory("dir").toFile();
        File in = File.createTempFile("abc", ".y", dir);
        try (FileWriter w = new FileWriter(in)) {
            w.write("text");
        }
        String result = said(plain) + " " + said(usual) + " " + said(in) + in.getParentFile().equals(dir);
        result += " " + plain.getParentFile().equals(new File(System.getProperty("java.io.tmpdir")));
        result += " " + in.delete() + dir.delete() + plain.delete() + usual.delete();
        try {
            File.createTempFile("ab", ".x");
        } catch (IllegalArgumentException e) {
            result += " " + e.getMessage();
        }
        try {
            File.createTempFile("abc", ".x", dir);
        } catch (IOException e) {
            result += ", " + e.getMessage();
        }
        return result;
    }

    private static String said(File f) {
        String name = f.getName();
        return name.substring(0, 3) + name.substring(name.length() - 2) + f.isFile() + f.length();
    }
}
