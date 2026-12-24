package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.files.DrivePaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchService;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a run is on Windows, as far as another host can show it. For paths, a JVM of its own, with {@code determino.internal.windowsPaths} set, has the
 * file system that runs have on Windows. {@code Q:\x} is then the name of a file in the JVM's directory, so that a write
 * that gets through to the host is seen there. {@code ClassPathResourcesTest}, run on Windows, has the rest.
 */
class WindowsPathsTest {
    @TempDir
    Path dir;

    /** {@code Files.writeString} of a path from a class path's file wrote to the host's own file. */
    @Test
    @Tag("reproducer")
    void aDrivesFileIsOfTheRunsDisk() throws Exception {
        assertEquals("no such file /Q:/left.txt", run("write", false));
        assertEquals("ab 2 [dir]", run("sameFile", false));
        assertNothingLeft();
    }

    /** The guard took a call that {@code FilesRt} gave to the JDK for determino's own, and let it through. */
    @Test
    @Tag("reproducer")
    void aHostsPathGivenToTheJdkIsRefused() throws Exception {
        String label = run("write", true);
        assertTrue(label.startsWith("UNSUPPORTED(real I/O (the host's files)"), label);
        assertTrue(label.contains("through java.nio.file.Files.writeString, from examples.files.DrivePaths.write("), label);
        assertNothingLeft();
    }

    /** javac looks for its class path by the JDK's own calls, which found a path of the run's and were refused. */
    @Test
    @Tag("reproducer")
    void javacFindsNothingByARunsPath() throws Exception {
        assertEquals("true true", run("javac", false));
    }

    /** A library that isn't there was looked for by the run's path, which that file system refuses. */
    @Test
    @Tag("reproducer")
    void aLibraryThatIsNotThereIsMissing() throws Exception {
        assertEquals("Can't load library: /opt/none/libnone.so", run("libraries", false));
    }

    /** Windows' JDK's bean is of the interface that all systems' are; a run's is Linux's, whatever the host's. */
    @Test
    @Tag("reproducer")
    void theOperatingSystemsBeanIsLinuxs() {
        class Windows {
            abstract static class Bean implements com.sun.management.OperatingSystemMXBean {}
        }
        assertTrue(List.of(ManagementBeans.interfaces(Windows.Bean.class))
                .contains(com.sun.management.UnixOperatingSystemMXBean.class));
    }

    private void assertNothingLeft() throws Exception {
        try (var left = Files.list(dir)) {
            assertEquals(List.of(), left.toList());
        }
    }

    private String run(String program, boolean unknown) throws Exception {
        Process p = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-XX:+EnableDynamicAgentLoading",
                        "-Ddetermino.internal.windowsPaths=true",
                        "-cp",
                        System.getProperty("java.class.path"),
                        Main.class.getName(),
                        program,
                        "" + unknown)
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), out);
        return out.lines()
                .filter(l -> l.startsWith("label "))
                .findFirst()
                .orElse("label " + out)
                .substring("label ".length());
    }

    static final class Main {
        public static void main(String[] args) {
            Scenario s = Scenario.of(DrivePaths.class, args[0]);
            if (Boolean.parseBoolean(args[1])) {
                s.run(Oracle.usual()); // It puts the agent in, which says what the host's file system is.
                try (var left = Files.list(Path.of(""))) {
                    for (Path p : new ArrayList<>(left.toList())) {
                        Files.delete(p);
                    }
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                RunFileSystem.hostIs(new Unknown());
            }
            System.out.println("label " + s.run(Oracle.usual()).label());
            System.exit(0);
        }
    }

    /** Gives the host's paths, which are not of this file system: so {@code FilesRt} takes them for another one's. */
    private static final class Unknown extends FileSystem {
        private final FileSystem hosts = FileSystems.getDefault();

        @Override
        public Path getPath(String first, String... more) {
            return hosts.getPath(first, more);
        }

        @Override
        public FileSystemProvider provider() {
            return hosts.provider();
        }

        @Override
        public void close() {}

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public String getSeparator() {
            return hosts.getSeparator();
        }

        @Override
        public Iterable<Path> getRootDirectories() {
            return hosts.getRootDirectories();
        }

        @Override
        public Iterable<FileStore> getFileStores() {
            return hosts.getFileStores();
        }

        @Override
        public Set<String> supportedFileAttributeViews() {
            return hosts.supportedFileAttributeViews();
        }

        @Override
        public PathMatcher getPathMatcher(String syntaxAndPattern) {
            return hosts.getPathMatcher(syntaxAndPattern);
        }

        @Override
        public UserPrincipalLookupService getUserPrincipalLookupService() {
            return hosts.getUserPrincipalLookupService();
        }

        @Override
        public WatchService newWatchService() throws java.io.IOException {
            return hosts.newWatchService();
        }
    }
}
