package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.tools.ToolProvider;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A program reads its own resources in a run, however it asks; nothing else of the host's ({@link examples.OwnResources}). */
class ClassPathResourcesTest {
    private static String run(String method) {
        return Scenario.of(examples.OwnResources.class, method)
                .memoryModel(MemoryModel.SEQUENTIAL)
                .run(Oracle.usual())
                .label();
    }

    @Test
    @Tag("reproducer")
    void ofADirectoryOfTheClassPath() throws Exception {
        assertEquals(examples.OwnResources.directory(), run("directory"));
    }

    @Test
    @Tag("reproducer")
    void ofAJarOfTheClassPath() throws Exception {
        assertEquals("true true true", examples.OwnResources.jar());
        assertEquals("true true true", run("jar"));
    }

    /** The JDK's code opens a URL as the program does: a class path's file, else the run's own disk. */
    @Test
    @Tag("reproducer")
    void aUrlTheJdkOpens() {
        assertEquals("hello greeting", run("parsed"));
        assertEquals("mine", run("ownDisk"));
        assertEquals("not there", run("hostsFile"));
    }

    /** The class path's files are on the run's disk, where their URLs say; nothing written there reaches the host. */
    @Test
    @Tag("reproducer")
    void asFiles() throws Exception {
        String jvm = examples.OwnResources.files();
        assertEquals("true 27 true true true false <greeting>hello</greeting> 27 true", jvm);
        assertEquals(jvm, run("files"));
        assertEquals("made <changed/> true false false", run("written"));
        assertEquals(jvm, examples.OwnResources.files());
    }

    /** Groovy lists the default imports' classes so: before, their paths were looked for on the run's disk. */
    @Test
    @Tag("reproducer")
    void aJarAsAFileSystem() throws Exception {
        String said = "/org/junit/jupiter/api/Test.class true, the same true, open already, copied true, closed,"
                + " by its path true false";
        if (java.io.File.separatorChar == '/') { // It writes to /tmp, which Windows hasn't.
            assertEquals(said, examples.OwnResources.jarFileSystem());
        }
        assertEquals(said, run("jarFileSystem"));
        assertEquals(said, run("jarFileSystem")); // The JDK keeps those open by URI: not from one run to the next.
    }

    /** It said that there was no such file, to a program that asked for one to be made. */
    @Test
    @Tag("reproducer")
    void aNewZipAsAFileSystemIsNotModelled() {
        assertEquals(
                "UNSUPPORTED(FileSystems.newFileSystem of /tmp/new.zip with create=true: the JDK would make the zip on the host's"
                        + " disk (not modelled). java.util.zip.ZipOutputStream makes one on the run's own (reached on thread"
                        + " \"main\"))",
                Scenario.of(examples.files.NewZip.class, "in", "/tmp").run(Oracle.usual()).label().strip());
        assertEquals( // As the JVM says.
                "THREW(main: java.nio.file.NoSuchFileException: /none/new.zip)",
                Scenario.of(examples.files.NewZip.class, "in", "/none").run(Oracle.usual()).label().strip());
    }

    /** The jar is one this JVM may write to, as those of a developer's own repository are. */
    @Test
    @Tag("reproducer")
    void aJarOfTheClassPathIsReadOnly() throws Exception {
        Path jar = Path.of(org.junit.jupiter.api.Test.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        assertTrue(Files.isWritable(jar), "or this shows nothing");
        byte[] before = Files.readAllBytes(jar);
        String said = Scenario.of(examples.OwnResources.class, "writeIntoAJar", jar.toString())
                .memoryModel(MemoryModel.SEQUENTIAL)
                .run(Oracle.usual())
                .label();
        org.junit.jupiter.api.Assertions.assertArrayEquals(before, Files.readAllBytes(jar));
        assertEquals("read-only", said);
    }

    @Test
    @Tag("reproducer")
    void aJarByJarFile() throws Exception {
        assertEquals("true true true", examples.OwnResources.jarFile());
        assertEquals("true true true", run("jarFile"));
        assertEquals("/tmp/absent.jar", run("absentJar"));
    }

    /**
     * A class loader of the program's reads the class path, and no other file of the host's unless that is allowed. One of
     * the run's own disk isn't modelled: the JDK's code would look for it on the host's.
     */
    @Test
    @Tag("reproducer")
    void aClassLoaderReadsNothingElseOfTheHosts(@TempDir Path host) throws Exception {
        Files.writeString(host.resolve("a.txt"), "the host's");
        Scenario hosts = Scenario.of(
                        examples.OwnResources.class,
                        "hostsDirectory",
                        host.toUri().toURL().toString())
                .memoryModel(MemoryModel.SEQUENTIAL);
        String said = hosts.run(Oracle.usual()).label();
        assertTrue(said.contains("isn't on the class path"), said);
        assertTrue(run("ownDirectory").contains("a file of the run's own disk"), run("ownDirectory"));
        assertEquals("none", run("nowhere"));
        assertEquals(
                "true",
                hosts.realIo(RealIo.DEFAULT.allow("java.net.URLClassLoader"))
                        .run(Oracle.usual())
                        .label());
    }

    /** A program with a class path of its own, as the command line's {@code -cp} gives one, finds what is on it. */
    @Test
    @Tag("reproducer")
    void ofAProgramWithAClassPathOfItsOwn(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("Reads.java");
        Files.writeString(
                source,
                """
                public class Reads implements Runnable {
                    public void run() {}

                    public static String all() throws Exception {
                        try (java.io.InputStream in = Reads.class.getResourceAsStream("own.txt")) {
                            return new String(in.readAllBytes())
                                    + " " + java.util.Collections.list(Reads.class.getClassLoader().getResources("own.txt")).size()
                                    + " " + new java.io.File(Reads.class.getResource("own.txt").toURI()).length()
                                    + " " + java.util.ServiceLoader.load(Runnable.class).findFirst().map(r -> r.getClass().getName());
                        }
                    }
                }
                """);
        assertEquals(
                0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString()));
        Files.writeString(dir.resolve("own.txt"), "own");
        Files.createDirectories(dir.resolve("META-INF/services"));
        Files.writeString(dir.resolve("META-INF/services/java.lang.Runnable"), "Reads");
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.toUri().toURL()}, getClass().getClassLoader())) {
            assertEquals(
                    "own 1 3 Optional[Reads]",
                    Scenario.of(loader.loadClass("Reads"), "all")
                            .memoryModel(MemoryModel.SEQUENTIAL)
                            .run(Oracle.usual())
                            .label());
        }
    }

    /** A directory is no jar, and the JDK says so; the run ended UNSUPPORTED, and Spring Boot's web server didn't start. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aDirectoryIsNoJar() {
        assertEquals("java.io.FileNotFoundException: /tmp (Is a directory)", run("directoryAsAJar"));
    }
}
