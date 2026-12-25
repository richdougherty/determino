package nz.rd.determino.interp.os;

import java.util.Map;
import nz.rd.determino.interp.Platform;

/**
 * What a JVM asks of the operating system it runs on, as the run pretends it: the system's facts, its files, its
 * network, its clocks, its random bytes. Nothing here reaches the host's. {@link Linux}, {@link MacOs} and
 * {@link Windows} are the systems there are; each puts its parts together and says where it differs, with the rule.
 *
 * <p>The parts can be changed one at a time: a {@link FileSystem} variant by -Dinterp.fs (each system says which it
 * takes), the {@link Network}'s queue size by -Dinterp.net.queue, the {@link Entropy}'s seed by -Dinterp.entropy.
 *
 * <p>Also here, because they differ by system and not by file system: which of the system's calls the JDK's own
 * natives make for a sync (files.md M1, M2), and the words the system has for a refusal.
 */
public abstract class Os {
    public final Clock clock;
    public final FileSystem files;
    public final Network net;
    public final Entropy entropy = new Entropy(Long.getLong("interp.entropy", 0));

    /** What the machine has told somebody outside it (the guest's Outside): not lost when the power fails. */
    public final java.util.List<String> told = new java.util.ArrayList<>();

    protected Os(Clock clock, FileSystem files, Network net) {
        this.clock = clock;
        this.files = files;
        this.net = net;
        // The JDK's time zone data, which java.util.TimeZone reads from java.home: the host JDK's own file, as the
        // JDK's classes are the host's. Without it any Calendar fails in the program as if by its own fault.
        java.nio.file.Path zones = java.nio.file.Path.of(System.getProperty("java.home"), "lib", "tzdb.dat");
        if (java.nio.file.Files.isRegularFile(zones)) {
            String sep = String.valueOf(paths().separator());
            files.onShelf(javaHome() + sep + "lib" + sep + "tzdb.dat", () -> {
                try {
                    return java.nio.file.Files.readAllBytes(zones);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
        }
        String sep = String.valueOf(paths().separator());
        files.onShelf(javaHome() + sep + "conf" + sep + "security" + sep + "java.security", () -> SECURITY.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        for (String policy : new String[] {"default_US_export.policy", "default_local.policy"}) {
            files.onShelf(javaHome() + sep + "conf" + sep + "security" + sep + "policy" + sep + "unlimited" + sep + policy,
                    () -> "grant { permission javax.crypto.CryptoAllPermission; };\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        }
    }

    /**
     * The JDK's security properties, which java.security.Security reads from java.home: which providers there are, in
     * their order, and what a name's look-up and a key store go by. The run's own and not the host's file, which each
     * distribution and administrator may change. Left out: the lists of algorithms refused in certificates and TLS.
     */
    private static final String SECURITY = """
            security.provider.1=SUN
            security.provider.2=SunRsaSign
            security.provider.3=SunEC
            security.provider.4=SunJSSE
            security.provider.5=SunJCE
            security.provider.6=SunJGSS
            security.provider.7=SunSASL
            security.provider.8=XMLDSig
            security.provider.9=SunPCSC
            security.provider.10=JdkLDAP
            security.provider.11=JdkSASL
            security.provider.12=SunPKCS11
            securerandom.source=file:/dev/random
            securerandom.strongAlgorithms=NativePRNGBlocking:SUN,DRBG:SUN
            crypto.policy=unlimited
            keystore.type=pkcs12
            keystore.type.compat=true
            networkaddress.cache.negative.ttl=10
            """;

    /** What a program is told of a host name that there isn't. */
    public String unknownHost(String name) {
        return name + ": Name or service not known";
    }

    /** How many bytes each direction of a connection holds, for the system's {@link Loopback}. */
    protected static int netQueue() {
        return Integer.getInteger("interp.net.queue", 65536);
    }

    public static Os of(Platform.Os kind) {
        String fs = System.getProperty("interp.fs");
        return switch (kind) {
            case LINUX -> new Linux(fs);
            case MACOS -> new MacOs(fs);
            case WINDOWS -> new Windows(fs);
        };
    }

    protected static IllegalArgumentException noSuchFileSystem(String name, String system, String known) {
        return new IllegalArgumentException("no file system \"" + name + "\" for " + system + ": there is " + known);
    }

    /**
     * Puts a file that comes with the program's classes into the file system, as if it had been there from the start,
     * and gives its path as a URL has it.
     */
    public String programFile(int directory, String name, byte[] bytes) {
        String url = programDirectory(directory) + name;
        files.onShelfOnce(here(url), () -> bytes);
        return url;
    }

    /** The path, as a URL has it, of the directory that a class of the program's is in. A program that looks into it ends the run: what it would find isn't all there. */
    public String programDirectory(int directory) {
        String url = (programRoot().isEmpty() ? "" : "/" + programRoot()) + "/program/classes" + (directory == 0 ? "" : directory) + "/";
        String path = here(url);
        files.onShelfOnce(path.substring(0, path.length() - 1), () -> {
            throw new nz.rd.determino.interp.Unmodelled("the directory of the program's own classes (" + path + ")");
        });
        return url;
    }

    /** Has the program's own files found by their names too, whoever looks for one. */
    public void programFiles(java.util.function.Function<String, java.util.Map<Integer, byte[]>> files, java.util.function.Predicate<String> isDirectory) {
        java.util.regex.Pattern own = java.util.regex.Pattern.compile("(?:" + programRoot() + "/)?/?program/classes([0-9]*)/+(.+)");
        this.files.onLook(path -> {
            java.util.regex.Matcher m = own.matcher(path.replace(paths().separator(), '/'));
            if (!m.matches()) {
                return;
            }
            int directory = m.group(1).isEmpty() ? 0 : Integer.parseInt(m.group(1));
            byte[] found = files.apply(m.group(2)).get(directory);
            if (found != null) {
                programFile(directory, m.group(2), found);
            } else if (isDirectory.test(m.group(2))) {
                throw new nz.rd.determino.interp.Unmodelled("the directory of the program's own classes (" + path + ")");
            }
        });
    }

    /** What this system calls the file of a URL. */
    private String here(String url) {
        return (programRoot().isEmpty() ? url : url.substring(1)).replace("/", String.valueOf(paths().separator()));
    }

    /** The drive that the program's files are on, where a system has drives. */
    String programRoot() {
        return "";
    }

    // ---- facts ----

    /** The system's name, as the JDK's os.name has it. */
    public abstract String name();

    /** The system's release, as the JDK's os.version has it. */
    public abstract String version();

    public abstract PathRules paths();

    /** What divides the paths of a list, as in PATH. */
    public abstract char pathSeparator();

    public abstract String lineSeparator();

    public abstract String workingDirectory();

    public abstract String temporaryDirectory();

    public abstract String homeDirectory();

    /** Where the JDK is installed. Nothing is there: the run's JDK is the image the referee steps, not files of this system. */
    public abstract String javaHome();

    public int processors() {
        return 4;
    }

    public long processId() {
        return 4711;
    }

    /** The environment's variables. */
    public abstract Map<String, String> environment();

    /** A system property as this operating system's JDK would have it, or null. */
    public String property(String key) {
        return switch (key) {
            case "os.name" -> name();
            case "os.version" -> version();
            case "line.separator" -> lineSeparator();
            case "file.separator" -> String.valueOf(paths().separator());
            case "path.separator" -> String.valueOf(pathSeparator());
            case "user.dir" -> workingDirectory();
            case "user.home" -> homeDirectory();
            case "user.name" -> "run";
            case "java.home" -> javaHome();
            case "java.io.tmpdir" -> temporaryDirectory();
            case "file.encoding", "native.encoding", "stdout.encoding", "sun.jnu.encoding" -> "UTF-8";
            case "java.version", "java.specification.version", "java.vm.specification.version", "java.runtime.version", "java.vm.version" -> JDK;
            case "java.class.version" -> (44 + Integer.parseInt(JDK)) + ".0";
            case "java.specification.name" -> "Java Platform API Specification";
            case "java.vm.specification.name" -> "Java Virtual Machine Specification";
            case "java.specification.vendor", "java.vm.specification.vendor" -> "Oracle Corporation";
            // Whose JDK it is, in the words of a build that nobody has put a name to.
            case "java.vendor", "java.vm.vendor" -> "N/A";
            case "java.version.date" -> System.getProperty("java.version.date"); // of the JDK whose classes are stepped
            case "java.vendor.url", "java.vendor.url.bug" -> "https://openjdk.org/";
            case "java.runtime.name" -> "OpenJDK Runtime Environment";
            case "java.vm.name" -> "OpenJDK 64-Bit Server VM";
            case "java.vm.info" -> "mixed mode";
            // The program's classes come from the referee and are no files of this system.
            case "java.class.path", "java.library.path" -> "";
            case "stderr.encoding" -> "UTF-8";
            case "sun.arch.data.model" -> "64";
            case "sun.cpu.endian" -> "little";
            case "user.language" -> "en";
            case "user.country" -> "US";
            case "user.timezone" -> "UTC"; // the run's own: no host's zone reaches it
            default -> null;
        };
    }

    /** The names {@link #property} answers, for the program's System.getProperties(). */
    public java.util.List<String> propertyNames() {
        return java.util.List.of("os.name", "os.arch", "os.version", "line.separator", "file.separator", "path.separator", "user.dir", "user.home", "user.name",
                "java.home", "java.io.tmpdir", "file.encoding", "native.encoding", "stdout.encoding", "stderr.encoding", "sun.jnu.encoding",
                "java.version", "java.version.date", "java.specification.version", "java.vm.specification.version", "java.runtime.version", "java.vm.version",
                "java.class.version", "java.specification.name", "java.vm.specification.name", "java.specification.vendor",
                "java.vm.specification.vendor", "java.vendor", "java.vm.vendor", "java.vendor.url", "java.vendor.url.bug", "java.runtime.name",
                "java.vm.name", "java.vm.info", "java.class.path", "java.library.path", "sun.arch.data.model", "sun.cpu.endian", "user.language",
                "user.country", "user.timezone");
    }

    /** The release of the JDK whose classes are stepped, which is the one the referee itself runs on. */
    private static final String JDK = String.valueOf(Runtime.version().feature());

    // ---- what the JDK's natives for this system do ----

    /** Whether java.io.File's and java.nio.file's own path handling, in the JDK image the referee steps, is this system's. */
    public boolean pathsAreTheSteppedJdks() {
        return true;
    }

    /**
     * Whether the JDK's SocketChannel for this system ends its output before it closes, as java.net.Socket does on
     * every system. Only Windows' does (sun.nio.ch.Net.shouldShutdownWriteBeforeClose, read in JDK 21): it is why a
     * channel's close with bytes unread gives the peer an end there and a reset on Linux (mac-windows.md section 2,
     * row "CloseChannel"; linux-sockets.md "Closing").
     */
    public boolean channelsEndOutputBeforeClose() {
        return false;
    }

    /** The system call behind FileDescriptor.sync (files.md M2). */
    public FileSystem.Sync descriptorSync() {
        return FileSystem.Sync.FSYNC;
    }

    /** The system call behind FileChannel.force (files.md M1). */
    public abstract FileSystem.Sync channelForce(boolean metadata);

    /** Whether File.renameTo replaces a file that has the new name. */
    public boolean renameReplaces() {
        return true;
    }

    /** The system's words for a refusal. */
    public String says(FileSystem.Why why) {
        return switch (why) {
            case NO_SUCH_FILE -> "No such file or directory";
            case EXISTS -> "File exists";
            case NOT_A_DIRECTORY -> "Not a directory";
            case IS_A_DIRECTORY -> "Is a directory";
            case NOT_EMPTY -> "Directory not empty";
            case DENIED -> "Permission denied";
            case IN_USE -> "Device or resource busy";
            case BAD_DESCRIPTOR -> "Bad file descriptor";
            case IO_ERROR -> "Input/output error";
            case NO_SPACE -> "No space left on device";
            case INVALID -> "Invalid argument";
            case AFTER_CRASH -> "descriptor from before the power failed";
        };
    }

    /** The clocks, the disk, the network, how far the random stream has been read, how much was told outside. (What a system is, its facts, is not state.) */
    public void state(nz.rd.determino.interp.Digest d) {
        d.in("clock");
        clock.state(d);
        d.out().in("entropy");
        entropy.state(d);
        d.out().in("files");
        files.state(d);
        d.out().in("network");
        net.state(d);
        d.out();
        d.named("told outside").add(told.size()); // all a program can ask of it
    }
}
