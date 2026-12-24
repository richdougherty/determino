package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.release.HostFiles;
import java.io.InputStream;
import java.net.URL;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * What a {@code file:} or {@code jar:} URL reads in a run. The JDK's file URL handler reads the host's disk, so a
 * program once read any host file through a URL, whatever {@link RealIo} said ({@code /etc/hostname} under
 * {@code STRICT}). Now a file URL names a file of the run's disk, unless it names one of the class path: the
 * program's own resources, which the class loader reads from the host's class path.
 */
class HostFilesTest {
    private static Scenario typical(Class<?> c, String... args) {
        return Scenario.main(c, args).memoryModel(MemoryModel.X86_64).edition(Edition.E2026_12_TYPICAL);
    }

    private static Outcome run(Scenario s) {
        return s.run(Oracle.usual());
    }

    @Test
    void aHostFileIsNotReadThroughAFileUrlWhateverThePolicy() {
        for (RealIo policy : new RealIo[] {RealIo.DEFAULT, RealIo.REPORT, RealIo.STRICT}) {
            for (String host : new String[] {"/etc/hostname", "/etc/passwd"}) {
                Outcome o = run(typical(HostFiles.ViaUrl.class, host).realIo(policy));
                assertEquals(Outcome.Kind.FINISHED, o.kind(), policy + " " + o.label());
                assertEquals("caught FileNotFoundException: " + host + " (No such file or directory)", o.label(), policy.toString());
            }
        }
    }

    /** A path that climbs out of a class path entry is not one of its files: the run's disk, as any other. */
    @Test
    void aPathThatClimbsOutOfTheClassPathIsTheRunsDisk() throws Exception {
        java.nio.file.Path classes = java.nio.file.Path.of(
                HostFilesTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        // The class path as the run's URLs name it: /home/me/classes on Linux, /C:/Users/me/classes on Windows.
        String base = classes.toUri().getPath().replaceAll("/$", "");
        String climb = base + "/..".repeat(base.split("/").length - 1) + "/etc/hostname";
        Outcome o = run(typical(HostFiles.ViaUrl.class, climb));
        assertEquals("caught FileNotFoundException: /etc/hostname (No such file or directory)", o.label(), climb);
    }

    @Test
    void aRunFileIsReadThroughItsFileUrl() {
        Outcome o = run(typical(HostFiles.RunFile.ThroughUrl.class, "/work/a.txt", "/work")
                .file("/work/a.txt", "hello"));
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label() + " " + o.detail());
        String label = o.label();
        assertTrue(label.startsWith("type=text/plain length=5 header=5 fields=[content-length, content-type, last-modified] read: hello dir: a.txt"), label);
    }

    /**
     * A file URL with a space it didn't escape, as {@code "file:" + path} makes one: the JDK's handler takes it, and so
     * does the run's (once a MalformedURLException, because the URL is not a URI).
     */
    @Test
    void aRunFileIsReadThroughAFileUrlWithAnUnescapedSpace() {
        Outcome o = run(typical(HostFiles.ViaUrl.class, "/My Files/a.txt").file("/My Files/a.txt", "hello"));
        assertEquals("read 5 bytes: hello", o.label(), o.detail());
    }

    @Test
    void aJarOfTheHostSDiskIsRefusedAndOneOfTheClassPathIsRead() throws Exception {
        // A jar of the class path, as a resource's URL gives it: ASM's, from the local repository.
        URL asm = org.objectweb.asm.ClassReader.class.getResource("ClassReader.class");
        int bang = asm.getPath().indexOf('!');
        String onClassPath = "jar:" + asm.getPath().substring(0, bang) + "!/META-INF/MANIFEST.MF";
        assertTrue(onClassPath.startsWith("jar:file:"), onClassPath);
        Outcome o = run(typical(HostFiles.JarUrl.ThroughUrl.class, onClassPath, "jar:file:/etc/hostname!/x"));
        // The second is refused: the run ends there, after the first was read.
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label() + " " + o.detail());
        assertEquals(java.util.List.of("read 506 bytes"), o.output()); // The manifest, from the class path's jar.
        assertTrue(o.detail().contains("a jar of the host's disk, not on the class path"), o.detail());
    }

    @Test
    void aClassPathResourceIsReadThroughItsUrl() throws Exception {
        // The program's own resource, by the URL the class loader gave: the host's class path, as before.
        URL resource = HostFiles.class.getResource("HostFiles.class");
        try (InputStream in = resource.openStream()) {
            assertTrue(in.readAllBytes().length > 0);
        }
    }
}
