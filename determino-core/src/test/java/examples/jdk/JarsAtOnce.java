package examples.jdk;

import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Map;

/** Two threads that each open one jar's file system, by its URI. */
public class JarsAtOnce {
    private static URI aJar() throws Exception {
        Path jar = Path.of(org.objectweb.asm.Type.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        return URI.create("jar:" + jar.toUri());
    }

    private static String open(URI jar) {
        try {
            FileSystems.newFileSystem(jar, Map.of());
            return "opened";
        } catch (FileSystemAlreadyExistsException e) {
            return "open already";
        } catch (Exception e) {
            return e.toString();
        }
    }

    public static String bothOpen() throws Exception {
        URI jar = aJar();
        String[] child = new String[1];
        Thread t = new Thread(() -> child[0] = open(jar));
        t.start();
        String own = open(jar);
        t.join();
        return own + ", " + child[0];
    }

    public static String oneFindsIt() throws Exception {
        URI jar = aJar();
        Thread t = new Thread(() -> open(jar));
        t.start();
        String found;
        try {
            FileSystem fs = FileSystems.getFileSystem(jar);
            found = fs.isOpen() ? "found" : "closed";
        } catch (FileSystemNotFoundException e) {
            found = "not yet";
        }
        t.join();
        return found;
    }
}
