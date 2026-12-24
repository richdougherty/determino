package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import nz.rd.determino.RealIo;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * The inventory of the JDK's native methods (jdk-natives.txt) and what the sandbox does with it: a native that
 * touches the outside world, reached through a JDK API the sandbox has no stand-in for, is refused where the program
 * reaches it.
 */
class JdkNativesTest {
    @Test
    void everyNativeMethodOfThisJdkIsReviewed() throws Exception {
        Map<String, RealIo.Kind> listed = JdkNatives.listed();
        List<JdkNatives.Native> missing = JdkNatives.scan().stream().filter(n -> !listed.containsKey(n.key())).toList();
        assertTrue(missing.isEmpty(), missing.size() + " native methods of JDK " + Runtime.version() + " aren't in jdk-natives.txt:\n"
                + missing.stream().map(n -> "  " + JdkNatives.suggest(n) + " " + n.module() + " " + n.key()).collect(Collectors.joining("\n")));
    }

    @Test
    void theOutsideWorldIsClassified() {
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("java/io/FileInputStream", "open0", "(Ljava/lang/String;)V"));
        assertEquals(RealIo.Kind.PROCESS, JdkNatives.kind("java/lang/ProcessImpl", "forkAndExec", "(I[B[B[BI[BI[B[IZ)I"));
        assertEquals(RealIo.Kind.NONE, JdkNatives.kind("java/lang/System", "arraycopy", "(Ljava/lang/Object;ILjava/lang/Object;II)V"));
    }

    /**
     * macOS's own natives are in the list (read from macOS JDK images with {@code JdkNatives <file> <java.home>...}),
     * so the guard traps them there too. Before, they were missing: unlisted is UNREVIEWED, and that isn't trapped.
     */
    @Test
    void macOsNativesThatReachTheOutsideAreTrapped() {
        assertEquals(RealIo.Kind.FD, JdkNatives.kind("sun/nio/ch/KQueue", "poll", "(IJIJ)I"));
        assertEquals(RealIo.Kind.NETWORK, JdkNatives.kind("sun/nio/ch/KQueue", "create", "()I"));
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("sun/nio/fs/BsdNativeDispatcher", "getfsstat", "()J"));
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("java/util/prefs/MacOSXPreferencesFile", "currentUser", "()J"));
        assertEquals(RealIo.Kind.HOST, JdkNatives.kind("apple/security/KeychainStore", "_scanKeychain", "()V"));
        assertEquals(RealIo.Kind.HOST, JdkNatives.kind(
                "sun/util/locale/provider/HostLocaleProviderAdapterImpl", "getDefaultLocale", "(I)Ljava/lang/String;"));
    }

    /**
     * Windows' JDKs (21 and 25, read from their images on Linux), the same way: java.io.File's WinNTFileSystem, the
     * registry behind Preferences, WEPoll and completion ports, NTLM's native credentials and the OS's entropy. Before
     * their rules the fallback made each of them NONE: listed, untrapped.
     */
    @Test
    void windowsNativesThatReachTheOutsideAreTrapped() {
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("java/io/WinNTFileSystem", "delete0", "(Ljava/io/File;)Z"));
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("java/io/WinNTFileSystem", "list0", "(Ljava/io/File;)[Ljava/lang/String;"));
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("java/util/prefs/WindowsPreferences", "WindowsRegSetValueEx", "(J[B[B)I"));
        assertEquals(RealIo.Kind.NETWORK, JdkNatives.kind("sun/nio/ch/WEPoll", "create", "()J"));
        assertEquals(RealIo.Kind.FD, JdkNatives.kind("sun/nio/ch/WEPoll", "wait", "(JJII)I"));
        assertEquals(RealIo.Kind.NETWORK, JdkNatives.kind("sun/nio/ch/Iocp", "createIoCompletionPort", "(JJII)J"));
        assertEquals(RealIo.Kind.NETWORK, JdkNatives.kind(
                "sun/nio/ch/WindowsAsynchronousSocketChannelImpl", "connect0", "(JZLjava/net/InetAddress;IJ)I"));
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("sun/nio/ch/WindowsAsynchronousFileChannelImpl", "lockFile", "(JJJZJ)I"));
        assertEquals(RealIo.Kind.HOST, JdkNatives.kind(
                "sun/net/www/protocol/http/ntlm/NTLMAuthSequence", "getCredentialsHandle", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)J"));
        assertEquals(RealIo.Kind.HOST, JdkNatives.kind("sun/security/provider/NativeSeedGenerator", "nativeGenerateSeed", "([B)Z"));
        assertEquals(RealIo.Kind.NETWORK, JdkNatives.kind(
                "com/sun/tools/jdi/SharedMemoryTransportService", "attach0", "(Ljava/lang/String;J)J"));
        assertEquals(RealIo.Kind.FILES, JdkNatives.kind("sun/nio/fs/WindowsNativeDispatcher", "CreateFile0", "(JIIJII)J"));
    }

    @Test
    void aRealProcessIsRefusedWhereTheProgramStartsIt() {
        Outcome o = Scenario.of(examples.env.Natives.class, "process").run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.toString());
    }

    /** On a file of the run's own disk: the JDK would look for it on the host's. */
    @Test
    void theJdksOwnFileAccessIsRefusedWhereTheProgramReachesIt() {
        Outcome o = Scenario.of(examples.env.Natives.class, "zipFile")
                .file("/home/guest/natives.zip", "not a zip")
                .run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.toString());
    }

    /** With no such file there is nothing to read, there or here: the JDK's own exception. */
    @Test
    void aZipFileThatIsNotThere() {
        Outcome o = Scenario.of(examples.env.Natives.class, "zipFile").run(Oracle.usual());
        assertTrue(o.label().contains("java.nio.file.NoSuchFileException: /home/guest/natives.zip"), o.toString());
    }

    /** What a management bean reads of the host is reported and allowed; what it writes was too. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aRunDumpsNoHeapAndSetsNoFlagOfTheHostsJvm(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        java.nio.file.Path file = dir.resolve("run.hprof");
        String dump = Scenario.of(examples.env.Natives.class, "heapDump", file.toString()).run(Oracle.usual()).label();
        assertTrue(dump.startsWith("UNSUPPORTED(real I/O (the host's files): "), dump);
        assertTrue(java.nio.file.Files.notExists(file));
        var jvm = java.lang.management.ManagementFactory.getPlatformMXBean(
                com.sun.management.HotSpotDiagnosticMXBean.class);
        String before = jvm.getVMOption("HeapDumpPath").getValue();
        String set = Scenario.of(examples.env.Natives.class, "jvmFlag").run(Oracle.usual()).label();
        assertTrue(set.startsWith("UNSUPPORTED(real I/O (the host's processes): "), set);
        org.junit.jupiter.api.Assertions.assertEquals(before, jvm.getVMOption("HeapDumpPath").getValue());
    }

    /** The guard took a class of the application's loader for determino's own, and the JDK's tools are of that loader. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void theJdksToolsReachNoFileOfTheHosts(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path source = java.nio.file.Files.writeString(dir.resolve("B.java"), "class B {}");
        java.nio.file.Path jar = dir.resolve("made.jar");
        refused("real I/O (the host's files): ", "jar", jar.toString(), dir.toString());
        refused("real I/O (the host's files): ", "javac", source.toString(), dir.toString());
        refused("real I/O (the host's processes): com.sun.tools.attach.VirtualMachine, through ", "attach");
        try (var left = java.nio.file.Files.list(dir)) {
            org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(source), left.toList());
        }
        org.junit.jupiter.api.Assertions.assertEquals(
                "true true", Scenario.of(examples.env.Natives.class, "javacInMemory").run(Oracle.usual()).label());
    }

    private static void refused(String why, String method, Object... args) {
        String label = Scenario.of(examples.env.Natives.class, method, args).run(Oracle.usual()).label();
        assertTrue(label.startsWith("UNSUPPORTED(" + why), label);
    }
}
