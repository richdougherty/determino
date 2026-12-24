package nz.rd.determino.internal.host;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import nz.rd.determino.RealIo.Kind;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Every native method of the JDK, with what it touches. Real I/O from the sandbox can only happen through one of
 * these (or the JVM itself), whichever JDK API a guest called and however deep inside the JDK the call is: so the
 * host agent puts a check in front of each one that touches the outside world ({@link Kind#trapped}), on guest
 * threads only (see {@code RealIoGuard}).
 *
 * <p>The list is a reviewed file, {@code jdk-natives.txt} next to this class: one line per native method, its kind,
 * module, class and name with descriptor. {@code JdkNativesTest} fails when the running JDK has a native method the
 * file doesn't list (a new JDK, or one built differently), with the kind {@link #suggest} proposes; regenerate with
 * {@code JdkNatives.main} and review the diff. A native method the file doesn't list is treated as
 * {@link Kind#UNREVIEWED}: not trapped, but reported by that test.
 */
public final class JdkNatives {
    private JdkNatives() {}

    /** A native method: module, owner (internal name), name and descriptor. */
    public record Native(String module, String owner, String name, String desc) implements Comparable<Native> {
        public String key() {
            return owner + "." + name + desc;
        }

        @Override
        public int compareTo(Native o) {
            int c = module.compareTo(o.module);
            return c != 0 ? c : key().compareTo(o.key());
        }
    }

    private static final String RESOURCE = "jdk-natives.txt";
    private static volatile Map<String, Kind> listed;
    private static volatile Map<String, String> modules;

    /** The reviewed list: native method key ({@code owner.name desc}) to kind. */
    public static Map<String, Kind> listed() {
        Map<String, Kind> m = listed;
        if (m == null) {
            m = new HashMap<>();
            Map<String, String> mods = new HashMap<>();
            try (InputStream in = JdkNatives.class.getResourceAsStream(RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException("no " + RESOURCE);
                }
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String line; (line = r.readLine()) != null; ) {
                    line = line.strip();
                    if (line.isEmpty() || line.startsWith("#")) {
                        continue;
                    }
                    String[] f = line.split("\\s+");
                    m.put(f[2], Kind.valueOf(f[0]));
                    mods.put(f[2], f[1]);
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            modules = mods;
            listed = m = Collections.unmodifiableMap(m);
        }
        return m;
    }

    /** The module a listed native method (by key) is in, or null. */
    public static String module(String key) {
        listed();
        return modules.get(key);
    }

    /** The kind of a native method by owner, name and descriptor; {@link Kind#UNREVIEWED} if it isn't listed. */
    public static Kind kind(String owner, String name, String desc) {
        return listed().getOrDefault(owner + "." + name + desc, Kind.UNREVIEWED);
    }

    /** Every native method of the running JDK's modules (from {@code jrt:/}). */
    public static List<Native> scan() throws IOException {
        return scan(FileSystems.getFileSystem(URI.create("jrt:/")));
    }

    /**
     * Every native method of the JDK at {@code javaHome}, which can be another platform's (a macOS or Windows JDK
     * unpacked on Linux): its {@code jrt:/} image is read, nothing of it runs.
     */
    public static List<Native> scan(Path javaHome) throws IOException {
        try (FileSystem fs =
                FileSystems.newFileSystem(URI.create("jrt:/"), java.util.Map.of("java.home", javaHome.toString()))) {
            return scan(fs);
        }
    }

    private static List<Native> scan(FileSystem fs) throws IOException {
        List<Native> out = new java.util.ArrayList<>();
        try (Stream<Path> files = Files.walk(fs.getPath("/modules"))) {
            for (Path p : (Iterable<Path>) files::iterator) {
                if (!p.toString().endsWith(".class")
                        || p.getFileName().toString().equals("module-info.class")) {
                    continue;
                }
                String module = p.getName(1).toString();
                new ClassReader(Files.readAllBytes(p))
                        .accept(
                                new ClassVisitor(Opcodes.ASM9) {
                                    String owner;

                                    @Override
                                    public void visit(
                                            int v, int access, String name, String sig, String sup, String[] itfs) {
                                        owner = name;
                                    }

                                    @Override
                                    public MethodVisitor visitMethod(
                                            int access, String name, String desc, String sig, String[] ex) {
                                        if ((access & Opcodes.ACC_NATIVE) != 0) {
                                            out.add(new Native(module, owner, name, desc));
                                        }
                                        return null;
                                    }
                                },
                                ClassReader.SKIP_CODE);
            }
        }
        Collections.sort(out);
        return out;
    }

    // ---- The review, as rules: what a native method of each class touches. A proposal; the file is the decision. ----

    private static final List<String> NONE_METHODS = List.of(
            "initIDs",
            "init",
            "init0",
            "initNative",
            "initialize",
            "initialize0",
            "registerNatives",
            "initOptionalSupportFields");

    /** Method-level decisions, by owner.name (any descriptor), ahead of the class rules. */
    private static final Map<String, Kind> METHODS = new TreeMap<>(Map.ofEntries(
            Map.entry("java/io/FileDescriptor.getHandle", Kind.NONE),
            Map.entry("java/io/FileDescriptor.getAppend", Kind.NONE),
            Map.entry("java/lang/ProcessHandleImpl.getCurrentPid0", Kind.HOST),
            Map.entry("java/lang/ProcessHandleImpl$Info.info0", Kind.PROCESS),
            Map.entry("java/lang/Runtime.availableProcessors", Kind.HOST),
            Map.entry("java/lang/Runtime.freeMemory", Kind.HOST),
            Map.entry("java/lang/Runtime.totalMemory", Kind.HOST),
            Map.entry("java/lang/Runtime.maxMemory", Kind.HOST),
            Map.entry("java/lang/System.currentTimeMillis", Kind.CLOCK),
            Map.entry("java/lang/System.nanoTime", Kind.CLOCK),
            Map.entry("jdk/internal/misc/VM.getNanoTimeAdjustment", Kind.CLOCK),
            Map.entry("java/util/TimeZone.getSystemTimeZoneID", Kind.HOST),
            Map.entry("java/util/TimeZone.getSystemGMTOffsetID", Kind.HOST),
            Map.entry("java/net/Inet4AddressImpl.getLocalHostName", Kind.HOST),
            Map.entry("java/net/Inet6AddressImpl.getLocalHostName", Kind.HOST),
            Map.entry("java/net/Inet4AddressImpl.isReachable0", Kind.NETWORK),
            Map.entry("java/net/Inet6AddressImpl.isReachable0", Kind.NETWORK),
            Map.entry("java/net/InetAddress.isIPv4Available", Kind.NONE),
            Map.entry("java/net/InetAddress.isIPv6Supported", Kind.NONE),
            Map.entry("sun/nio/ch/IOUtil.fdVal", Kind.NONE),
            Map.entry("sun/nio/ch/IOUtil.setfdVal", Kind.NONE),
            Map.entry("sun/nio/ch/IOUtil.iovMax", Kind.NONE),
            Map.entry("sun/nio/ch/IOUtil.writevMax", Kind.NONE),
            Map.entry("sun/nio/ch/IOUtil.fdLimit", Kind.HOST),
            Map.entry("sun/nio/ch/IOUtil.randomBytes", Kind.HOST),
            Map.entry("sun/nio/ch/EPoll.eventSize", Kind.NONE),
            Map.entry("sun/nio/ch/EPoll.eventsOffset", Kind.NONE),
            Map.entry("sun/nio/ch/EPoll.dataOffset", Kind.NONE),
            Map.entry("sun/nio/ch/KQueue.keventSize", Kind.NONE),
            Map.entry("sun/nio/ch/KQueue.identOffset", Kind.NONE),
            Map.entry("sun/nio/ch/KQueue.filterOffset", Kind.NONE),
            Map.entry("sun/nio/ch/KQueue.flagsOffset", Kind.NONE),
            Map.entry("sun/nio/ch/KQueue.register", Kind.FD),
            Map.entry("sun/nio/ch/WEPoll.eventSize", Kind.NONE),
            Map.entry("sun/nio/ch/WEPoll.eventsOffset", Kind.NONE),
            Map.entry("sun/nio/ch/WEPoll.dataOffset", Kind.NONE),
            Map.entry("sun/nio/ch/Iocp.getErrorMessage", Kind.NONE), // FormatMessage: an error code's text
            Map.entry("sun/nio/fs/LinuxWatchService.eventSize", Kind.NONE),
            Map.entry("sun/nio/fs/LinuxWatchService.eventOffsets", Kind.NONE),
            Map.entry("sun/nio/fs/UnixNativeDispatcher.strerror", Kind.NONE),
            Map.entry("sun/nio/fs/UnixNativeDispatcher.getcwd", Kind.HOST),
            Map.entry("sun/nio/ch/UnixFileDispatcherImpl.allocationGranularity0", Kind.NONE),
            Map.entry("sun/nio/ch/Net.isIPv6Available0", Kind.NONE),
            Map.entry("sun/nio/ch/Net.isReusePortAvailable0", Kind.NONE),
            Map.entry("sun/nio/ch/Net.isExclusiveBindAvailable", Kind.NONE),
            Map.entry("sun/nio/ch/Net.shouldShutdownWriteBeforeClose0", Kind.NONE),
            Map.entry("sun/nio/ch/Net.shouldSetBothIPv4AndIPv6Options0", Kind.NONE),
            Map.entry("sun/nio/ch/Net.canIPv6SocketJoinIPv4Group0", Kind.NONE),
            Map.entry("sun/nio/ch/Net.canJoin6WithIPv4Group0", Kind.NONE),
            Map.entry("sun/nio/ch/Net.canUseIPv6OptionsWithIPv4LocalAddress0", Kind.NONE),
            Map.entry("com/sun/management/internal/HotSpotDiagnostic.dumpHeap0", Kind.FILES),
            // They change the JVM that every later run is in; and a diagnostic command can do anything, a heap dump too.
            Map.entry("com/sun/management/internal/DiagnosticCommandImpl.executeDiagnosticCommand", Kind.PROCESS),
            Map.entry("com/sun/management/internal/Flag.setBooleanValue", Kind.PROCESS),
            Map.entry("com/sun/management/internal/Flag.setDoubleValue", Kind.PROCESS),
            Map.entry("com/sun/management/internal/Flag.setLongValue", Kind.PROCESS),
            Map.entry("com/sun/management/internal/Flag.setStringValue", Kind.PROCESS),
            Map.entry("java/lang/Shutdown.halt0", Kind.PROCESS),
            Map.entry("jdk/internal/misc/Signal.raise0", Kind.PROCESS),
            Map.entry("jdk/internal/misc/Signal.handle0", Kind.PROCESS),
            Map.entry("jdk/internal/misc/VM.getuid", Kind.HOST),
            Map.entry("jdk/internal/misc/VM.geteuid", Kind.HOST),
            Map.entry("jdk/internal/misc/VM.getgid", Kind.HOST),
            Map.entry("jdk/internal/misc/VM.getegid", Kind.HOST),
            Map.entry("jdk/internal/misc/VM.getRuntimeArguments", Kind.HOST),
            Map.entry("jdk/internal/util/SystemProps$Raw.platformProperties", Kind.HOST),
            Map.entry("jdk/internal/util/SystemProps$Raw.vmProperties", Kind.HOST)));

    /** Class-level decisions: the longest matching prefix of the owner wins. */
    private static final Map<String, Kind> CLASSES = new TreeMap<>(Map.ofEntries(
            Map.entry("java/io/Console", Kind.HOST),
            Map.entry("java/io/FileCleanable", Kind.FILES),
            Map.entry("java/io/FileDescriptor", Kind.FILES),
            Map.entry("java/io/FileInputStream", Kind.FILES),
            Map.entry("java/io/FileOutputStream", Kind.FILES),
            Map.entry("java/io/RandomAccessFile", Kind.FILES),
            Map.entry("java/io/UnixFileSystem", Kind.FILES),
            Map.entry("java/io/WinNTFileSystem", Kind.FILES), // Windows' java.io.File
            Map.entry("sun/io/Win32ErrorMode", Kind.HOST), // SetErrorMode: the process's own error mode
            Map.entry("java/lang/ProcessEnvironment", Kind.HOST),
            Map.entry("java/lang/ProcessHandleImpl", Kind.PROCESS),
            Map.entry("java/lang/ProcessImpl", Kind.PROCESS),
            Map.entry("java/net/Inet4AddressImpl", Kind.DNS),
            Map.entry("java/net/Inet6AddressImpl", Kind.DNS),
            Map.entry("java/net/NetworkInterface", Kind.HOST),
            Map.entry("java/nio/MappedMemoryUtils", Kind.FILES),
            Map.entry("java/util/prefs/FileSystemPreferences", Kind.FILES),
            Map.entry("java/util/prefs/MacOSXPreferencesFile", Kind.FILES), // ~/Library/Preferences
            Map.entry(
                    "java/util/prefs/WindowsPreferences", Kind.FILES), // the registry, HKCU\\Software\\JavaSoft\\Prefs
            Map.entry("apple/security/KeychainStore", Kind.HOST), // the user's keychain
            Map.entry("sun/util/locale/provider/HostLocaleProviderAdapterImpl", Kind.HOST), // the OS's locale settings
            Map.entry("jdk/internal/foreign/abi/", Kind.NATIVE_CODE),
            Map.entry("jdk/internal/io/JdkConsoleImpl", Kind.HOST),
            Map.entry("jdk/internal/loader/NativeLibraries", Kind.NATIVE_CODE),
            Map.entry("jdk/internal/loader/NativeLibrary", Kind.NATIVE_CODE),
            Map.entry("jdk/internal/loader/RawNativeLibraries", Kind.NATIVE_CODE),
            Map.entry("jdk/internal/platform/", Kind.HOST),
            Map.entry("jdk/net/", Kind.NETWORK),
            Map.entry("sun/management/", Kind.HOST),
            Map.entry("com/sun/management/internal/", Kind.HOST),
            Map.entry("sun/net/dns/", Kind.HOST),
            Map.entry("sun/net/spi/DefaultProxySelector", Kind.HOST),
            Map.entry("sun/net/sdp/", Kind.NETWORK),
            Map.entry("sun/net/www/protocol/http/ntlm/", Kind.HOST), // Windows' SSPI: the logged-on user's credentials
            Map.entry("sun/net/PortConfig", Kind.NONE),
            Map.entry("sun/nio/ch/DatagramChannelImpl", Kind.NETWORK),
            Map.entry("sun/nio/ch/DatagramDispatcher", Kind.NETWORK),
            Map.entry("sun/nio/ch/EPoll", Kind.NETWORK),
            Map.entry("sun/nio/ch/KQueue", Kind.NETWORK), // macOS's EPoll
            Map.entry("sun/nio/ch/WEPoll", Kind.NETWORK), // Windows' EPoll
            Map.entry("sun/nio/ch/Iocp", Kind.NETWORK), // Windows' completion ports, for asynchronous sockets and files
            Map.entry("sun/nio/ch/WindowsSelectorImpl", Kind.NETWORK),
            Map.entry("sun/nio/ch/WindowsAsynchronousSocketChannelImpl", Kind.NETWORK),
            Map.entry("sun/nio/ch/WindowsAsynchronousServerSocketChannelImpl", Kind.NETWORK),
            Map.entry("sun/nio/ch/WindowsAsynchronousFileChannelImpl", Kind.FILES),
            Map.entry("sun/nio/ch/EventFD", Kind.NETWORK),
            Map.entry("sun/nio/ch/FileDispatcherImpl", Kind.FILES),
            Map.entry("sun/nio/ch/FileKey", Kind.FILES),
            Map.entry("sun/nio/ch/IOUtil", Kind.NETWORK),
            Map.entry("sun/nio/ch/InheritedChannel", Kind.NETWORK),
            Map.entry("sun/nio/ch/NativeSocketAddress", Kind.NONE),
            Map.entry("sun/nio/ch/NativeThread", Kind.NONE),
            Map.entry("sun/nio/ch/Net", Kind.NETWORK),
            Map.entry("sun/nio/ch/PollSelectorImpl", Kind.NETWORK),
            Map.entry("sun/nio/ch/SocketDispatcher", Kind.NETWORK),
            Map.entry("sun/nio/ch/UnixAsynchronousSocketChannelImpl", Kind.NETWORK),
            Map.entry("sun/nio/ch/UnixDispatcher", Kind.FILES),
            Map.entry("sun/nio/ch/UnixDomainSockets", Kind.NETWORK),
            Map.entry("sun/nio/ch/UnixFileDispatcherImpl", Kind.FILES),
            Map.entry("sun/nio/ch/sctp/", Kind.NETWORK),
            Map.entry("sun/nio/fs/", Kind.FILES),
            Map.entry("sun/security/krb5/", Kind.HOST),
            Map.entry("sun/security/provider/NativeSeedGenerator", Kind.HOST), // the OS's entropy (CryptGenRandom)
            // JDWP's shared-memory transport (Windows): another JVM, through memory both map.
            Map.entry("com/sun/tools/jdi/SharedMemoryConnection", Kind.NETWORK),
            Map.entry("com/sun/tools/jdi/SharedMemoryTransportService", Kind.NETWORK),
            // jpackage on Windows: it rewrites executables and installers, and reads the registry.
            Map.entry("jdk/jpackage/internal/", Kind.FILES),
            Map.entry("jdk/jpackage/internal/WindowsRegistry", Kind.HOST),
            Map.entry("sun/security/jgss/wrapper/", Kind.NATIVE_CODE),
            Map.entry("com/sun/security/auth/module/", Kind.HOST),
            Map.entry("jdk/internal/agent/FileSystemImpl", Kind.FILES),
            Map.entry("sun/security/pkcs11/", Kind.NATIVE_CODE),
            Map.entry("sun/security/smartcardio/", Kind.NATIVE_CODE),
            Map.entry("sun/security/mscapi/", Kind.NATIVE_CODE),
            Map.entry("sun/tools/attach/", Kind.PROCESS)));

    /**
     * Natives of the file and network classes that act on a descriptor already open, by name: reads, writes, seeks,
     * sizes, syncs, locks, closes, polls, socket options and addresses, and directory streams already opened.
     */
    private static final java.util.regex.Pattern ON_DESCRIPTOR = java.util.regex.Pattern.compile(
            "(read|write|pread|pwrite|readv|writev|readBytes|writeBytes|readBytes0|writeBytes0|read0|write0|read1|write1|"
                    + "readv0|writev0|pread0|pwrite0|available|available0|skip0|position0|seek0|length0|size0|getFilePointer|"
                    + "setLength0|force0|truncate0|sync0|lock0|release0|close0|closeIntFD|cleanupClose0|preClose0|dup0|drain|"
                    + "drain1|transferTo0|transferFrom0|fstat0|fchmod0|fchown0|futimens0|fgetxattr0|fsetxattr0|fremovexattr0|"
                    + "flistxattr0|readdir0|closedir|rewind|getlinelen|isRegularFile0|isOther0|map0|unmap0|setDirect0|"
                    + "send0|receive0|sendOOB|shutdown|shutdown0|getIntOption0|setIntOption0|localPort|localInetAddress|"
                    + "remotePort|remoteInetAddress|localAddress0|poll|pollConnect|accept|accept0|listen|listen0|available|"
                    + "configureBlocking|ctl|wait|isLoaded0|load0|unload0|set0|dup|fdopendir|flistxattr|futimes0|posix_fadvise|"
                    + "endmntent|discardOOB|bufferedCopy0|directCopy0|blockOrUnblock4|blockOrUnblock6|joinOrDrop4|joinOrDrop6|"
                    + "getInterface4|getInterface6|setInterface4|setInterface6|disconnect0)");

    /** Modules nobody has reviewed natives in: listed, not trapped. */
    private static final List<String> UNREVIEWED_MODULES = List.of(
            "java.desktop",
            "jdk.internal.vm.ci",
            "jdk.hotspot.agent",
            "jdk.jfr",
            "jdk.internal.le",
            "jdk.accessibility",
            "jdk.jdwp.agent");

    /** The kind the rules propose for a native method. */
    public static Kind suggest(Native n) {
        if ((NONE_METHODS.contains(n.name()) && n.desc().startsWith("()"))
                || (n.owner().equals("sun/nio/ch/Net") && n.name().matches("poll[a-z]+Value"))
                || (n.owner().equals("sun/nio/ch/FileKey") && n.name().equals("init"))) {
            return Kind.NONE;
        }
        Kind k = METHODS.get(n.owner() + "." + n.name());
        if (k != null) {
            return k;
        }
        String best = null;
        for (String prefix : CLASSES.keySet()) {
            boolean match = prefix.endsWith("/")
                    ? n.owner().startsWith(prefix)
                    : n.owner().equals(prefix) || n.owner().startsWith(prefix + "$");
            if (match && (best == null || prefix.length() > best.length())) {
                best = prefix;
            }
        }
        if (best != null) {
            Kind c = CLASSES.get(best);
            boolean descriptor = (c == Kind.FILES || c == Kind.NETWORK)
                    && ON_DESCRIPTOR.matcher(n.name()).matches()
                    && !n.owner().startsWith("java/io/UnixFileSystem") // java.io.File's natives all take a path
                    && !n.owner().startsWith("java/io/WinNTFileSystem");
            return descriptor ? Kind.FD : c;
        }
        return UNREVIEWED_MODULES.contains(n.module()) ? Kind.UNREVIEWED : Kind.NONE;
    }

    /** "21-macos" for a JDK's {@code release} file: its feature version and, unless Linux, its OS. */
    private static String release(Path home) throws IOException {
        java.util.Properties p = new java.util.Properties();
        try (var in = Files.newBufferedReader(home.resolve("release"))) {
            p.load(in);
        }
        String version = p.getProperty("JAVA_VERSION", "").replace("\"", "");
        String os = p.getProperty("OS_NAME", "").replace("\"", "").toLowerCase(java.util.Locale.ROOT);
        String feature = version.split("[.+-]")[0];
        return os.isEmpty() || os.equals("linux") ? feature : feature + "-" + (os.equals("darwin") ? "macos" : os);
    }

    /**
     * Regenerates the list from the rules, adding the running JDK's natives to those already listed (run it on each
     * JDK determino supports): {@code JdkNatives <path to jdk-natives.txt>}, or {@code JdkNatives <file> <java.home>...}
     * to read other JDKs' images instead, another platform's included.
     */
    public static void main(String[] args) throws IOException {
        Path file = Path.of(args[0]);
        java.util.TreeSet<Native> all = new java.util.TreeSet<>();
        java.util.Set<String> jdks = new java.util.TreeSet<>();
        if (args.length == 1) {
            all.addAll(scan());
            jdks.add(Integer.toString(Runtime.version().feature()));
        }
        for (int i = 1; i < args.length; i++) {
            Path home = Path.of(args[i]);
            all.addAll(scan(home));
            jdks.add(release(home));
        }
        if (Files.exists(file)) {
            for (String line : Files.readAllLines(file)) {
                if (line.startsWith("# JDKs: ")) {
                    jdks.addAll(List.of(line.substring(8).strip().split(" ")));
                }
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.strip().split("\\s+");
                int dot = f[2].indexOf('.');
                int paren = f[2].indexOf('(');
                all.add(new Native(
                        f[1], f[2].substring(0, dot), f[2].substring(dot + 1, paren), f[2].substring(paren)));
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(
                        "# Every native method of the JDK and what it touches; see JdkNatives. Generated by JdkNatives.main from its\n")
                .append(
                        "# rules, on each JDK below (the union of their natives): edit the rules, not this file, and review the\n")
                .append("# diff. Kinds marked * are trapped on guest threads.\n# JDKs: ")
                .append(String.join(" ", jdks))
                .append("\n#\n");
        for (Kind k : Kind.values()) {
            sb.append("#  ").append(k.trapped ? "* " : "  ").append(k).append('\n');
        }
        sb.append('\n');
        for (Native n : all) {
            sb.append(String.format("%-11s %-22s %s%n", suggest(n), n.module(), n.key()));
        }
        Files.writeString(file, sb.toString());
    }
}
