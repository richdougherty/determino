package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URL;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The jar a {@code jar:} URL names. Its path is a {@code file:} URL's, escaped: a class path under a directory with a
 * space (macOS's {@code /Volumes/My Shared Files}) gives {@code jar:file:/Volumes/My%20Shared%20Files/...}, and that
 * jar was once taken to be {@code /Volumes/My%20Shared%20Files/...}, not on the class path, so a resource of it was
 * refused.
 */
class ClassPathTest {
    /** A host path from a URL's path: on Windows a path without a drive is on the current one. */
    private static Path host(String path) {
        return Path.of(path).toAbsolutePath();
    }

    @Test
    void aJarUrlsEscapesAreDecoded() throws Exception {
        assertEquals(host("/My Files/a.jar"), ClassPath.jarOf(new URL("jar:file:/My%20Files/a.jar!/META-INF/MANIFEST.MF")));
    }

    @Test
    void aJarUrlsUnescapedSpaceIsTakenAsItIs() throws Exception {
        assertEquals(host("/My Files/a.jar"), ClassPath.jarOf(new URL("jar:file:/My Files/a.jar!/x")));
    }

    @Test
    void aPlusIsAPlusAndAPathIsNormal() throws Exception {
        assertEquals(host("/c++/a.jar"), ClassPath.jarOf(new URL("jar:file:/c++/lib/../a.jar!/x")));
    }

    @Test
    void notAFileJarIsNone() throws Exception {
        assertNull(ClassPath.jarOf(new URL("jar:http://example.com/a.jar!/x")));
        assertNull(ClassPath.jarOf(new URL("jar:file:/bad%zz/a.jar!/x")));
    }

    /** {@code sun.java.command} of {@code java -jar}: the jar's path, spaces and all, then its arguments. */
    @Test
    void theLaunchedJarKeepsTheSpacesOfItsPath(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path jar = java.nio.file.Files.createFile(java.nio.file.Files.createDirectories(dir.resolve("My Files")).resolve("app.jar"));
        assertEquals(jar.toString(), ClassPath.launchedJar(jar + " an arg.jar more"));
        assertEquals("/no/such/a.jar", ClassPath.launchedJar("/no/such/a.jar b.jar"));
        assertNull(ClassPath.launchedJar("com.example.Main a b"));
        assertNull(ClassPath.launchedJar("com.example.Main lib.jar")); // A class, with an argument that ends .jar.
    }
}
