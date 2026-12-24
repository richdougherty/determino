package examples.files;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/** Asks about files: the sandbox answers from the files the test provided, never the host's. */
public class Exists {
    public static void main(String[] args) throws Exception {
        for (String p : new String[] {"/data/a.txt", "/data", "/data/missing", "/etc/os-release", "/tmp"}) {
            File f = new File(p);
            System.out.println(p + " file=" + f.exists() + "/" + f.isFile() + "/" + f.isDirectory() + "/" + f.length()
                    + " nio=" + Files.exists(Path.of(p)) + "/" + Files.isRegularFile(Path.of(p))
                    + "/" + Files.isDirectory(Path.of(p)) + "/" + Files.notExists(Path.of(p)));
        }
        File made = new File("/scratch/x/y");
        System.out.println("mkdirs=" + made.mkdirs() + " again=" + made.mkdirs() + " dir=" + made.isDirectory()
                + " parent=" + new File("/scratch").isDirectory() + " mkdir-orphan=" + new File("/nope/z").mkdir()
                + " tmp=" + new File(System.getProperty("java.io.tmpdir")).isDirectory() + " root=" + new File("/").isDirectory());
        try (var in = new java.io.FileInputStream("/data/a.txt")) {
            System.out.println(new String(in.readAllBytes()));
        }
    }
}
