package nz.rd.determino.internal.host;

import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import nz.rd.determino.RealIo;
import nz.rd.determino.internal.jdk.JdkClasses;
import nz.rd.determino.internal.sandbox.HostRt;

/**
 * Determino's side of the real I/O checks the host agent puts into the JDK (see {@link RealIo}, {@link JdkNatives}):
 * called in front of each trapped native method, on every thread. Off a run's threads, and when determino itself is
 * the caller, it does nothing. Otherwise it finds the site (the JDK method the program called, and the program's frame
 * calling it) and ends the run, reports the site once, or lets it be, as the run's {@link RealIo} says.
 */
public final class RealIoGuard {
    private RealIoGuard() {}

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final ClassLoader DETERMINO = RealIoGuard.class.getClassLoader();
    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();

    /** A site seen in this JVM: what was reached, through which JDK method, from which frame of the program. */
    public record Site(RealIo.Kind kind, String what, String api, String caller, String stack) {
        public String describe() {
            return kind + " " + what + ", through " + api + ", from " + caller;
        }
    }

    private static final Map<String, Site> SITES = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> COUNTS = new ConcurrentHashMap<>();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** Every site a run's thread reached in this JVM (allowed, reported or failed), with how often: for surveys. */
    public static Map<Site, Long> sites() {
        Map<Site, Long> m = new java.util.LinkedHashMap<>();
        SITES.forEach((k, s) -> m.put(s, COUNTS.get(k).get()));
        return m;
    }

    public static void check(String kindName, String what) {
        RealIo.Kind kind = RealIo.Kind.valueOf(kindName);
        what = named(what);
        if (BUSY.get() != null || nz.rd.determino.internal.engine.Engine.current() == null) {
            return;
        }
        BUSY.set(Boolean.TRUE);
        try {
            check(kind, what, WALKER.walk(s -> s.toList()));
        } finally {
            BUSY.remove();
        }
    }

    private static void check(RealIo.Kind kind, String what, List<StackWalker.StackFrame> frames) {
        // The first frame that isn't the JDK's says who asked; the JDK frame just above it, through what. Where no
        // frame says
        // so, the program asked: only the classes of OWN ask for determino.
        StackWalker.StackFrame api = null;
        StackWalker.StackFrame called = null; // The first method of the JDK's that programs can call.
        StackWalker.StackFrame caller = null;
        String by = null; // Without a caller: the class of determino's that is there instead, for the message.
        StackWalker.StackFrame stub = null;
        StackWalker.StackFrame stubs = null; // What the stub called.
        for (StackWalker.StackFrame fr : frames) {
            Class<?> c = fr.getDeclaringClass();
            if (c == RealIoGuard.class
                    || JdkClasses.isJdk(c)
                    || c.getName().startsWith("nz.rd.determino.internal.hostbridge.")
                    // The run's management beans, and the proxy the program called, passing a method to the JDK's
                    // own: the program asked, through them.
                    || c.getName().startsWith("nz.rd.determino.internal.sandbox.ManagementBeans")
                    // A run's default file system on Windows (RunFileSystem): the JDK's own code reached it.
                    || c.getName().startsWith("nz.rd.determino.internal.sandbox.RunFileSystem")
                    || java.lang.reflect.Proxy.isProxyClass(c)
                    // The JDK's, in a class loader of its own: reflection for its beans.
                    || c.getName().equals("sun.reflect.misc.Trampoline")) {
                if (c.getName().startsWith("jdk.nio.zipfs.") && readsOrClosesJar(fr, what)) {
                    return; // only a jar of the class path gets to be open as a file system (FilesRt), and read-only
                }
                if (kind != RealIo.Kind.HOST && describesHost(fr.getClassName())) {
                    kind = RealIo.Kind.HOST; // e.g. /proc and cgroup files read for an OperatingSystemMXBean
                }
                RealIo.Kind whole = NAMED_WHOLE.get(fr.getClassName());
                if (whole != null) {
                    kind = whole;
                    what = fr.getClassName();
                }
                if (loading(fr)) {
                    return; // the JVM loading a class or resource from the class path, or the JDK one of its own
                    // libraries
                }
                if (called == null && c.getName().startsWith("java.") && Modifier.isPublic(c.getModifiers())) {
                    called = fr;
                }
                if (api == null
                        || !java.lang.reflect.Proxy.isProxyClass(c)
                        || api.getClassName().startsWith("nz.rd.")) {
                    api = fr; // Not the JDK's proxy for a method handle, whose name has a number.
                }
                continue;
            }
            if (answersPrograms(c.getName())) {
                continue; // It gave the program's call to the JDK: the program asked.
            }
            if (fr.getMethodName().startsWith("$determino$")) {
                stub = fr;
                stubs = api;
                continue; // the rewriter's stub in the program's class, calling the JDK for it: its caller asked
            }
            if (c.getClassLoader() == DETERMINO && !c.getName().startsWith("nz.rd.determino.")) {
                caller = fr; // Of the class path: called by the JDK for the run, or by determino (a test's own oracle).
                continue;
            }
            if (c.getClassLoader() != DETERMINO) {
                caller = fr;
            } else if (caller != null || asksForItself(c)) {
                return; // determino called it, or asked
            } else if (stub == null) {
                api = called == null ? api : called;
                by = c.getName();
            } else {
                api = stubs;
                caller =
                        stub; // A reference to a JDK method that is all a thread runs: no other frame of the program's.
            }
            break;
        }
        if (caller != null && caller.getDeclaringClass().getClassLoader() == DETERMINO && caller != stub) {
            return; // The class path's, called for the run with no frame of determino's.
        }
        // Only now, not inside a class load: the run's classes may be loading (a class defined twice, else).
        RealIo policy = HostRt.realIo();
        if (policy == null || policy.off()) {
            return;
        }
        String apiName = api == null ? what : api.getClassName() + "." + api.getMethodName();
        if (HostRt.opensClassPathJar()
                && (apiName.equals("java.util.zip.ZipFile.<init>")
                        || apiName.equals("java.util.jar.JarFile.<init>")
                        || apiName.equals("java.nio.file.FileSystems.newFileSystem"))) {
            return; // A jar of the class path: FilesRt.openingJar looked.
        }
        // Without the class loader's name: each run's loader has its own, and a site is the same in all of them.
        String callerName = caller == null
                ? "no code of the program's that is on the stack" + (by == null ? "" : " (" + by + " called the JDK)")
                : caller.getClassName() + (caller == stub ? "" : "." + caller.getMethodName()) + "("
                        + caller.getFileName() + ":" + caller.getLineNumber() + ")";
        RealIo.Action action = policy.action(kind, apiName, callerName);
        String key = kind + " " + what + " " + apiName + " " + callerName;
        COUNTS.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
        if (!SITES.containsKey(key)) {
            StringBuilder stack = new StringBuilder();
            for (StackWalker.StackFrame fr : frames) {
                if (fr.getDeclaringClass() != RealIoGuard.class
                        && !fr.getClassName().startsWith("nz.rd.determino.internal.hostbridge.")) {
                    stack.append("    at ").append(fr.toStackTraceElement()).append('\n');
                }
            }
            SITES.putIfAbsent(key, new Site(kind, what, apiName, callerName, stack.toString()));
        }
        Site site = SITES.get(key);
        switch (action) {
            case ALLOW -> {}
            case REPORT -> {
                if (REPORTED.add(key)) {
                    System.err.print("determino: thread \"" + HostRt.runThreadName() + "\" reached real I/O ("
                            + describe(kind)
                            + "): " + what + ", through " + apiName + ", from " + callerName + ". Allowed (RealIo"
                            + " reports this kind). Reported once per site.\n" + site.stack());
                }
            }
            case FAIL -> HostRt.realIoFailed("real I/O (" + describe(kind) + "): " + what + ", through " + apiName
                    + ", from "
                    + callerName + ". Stopped before the call: nothing outside the run happened. The sandbox doesn't"
                    + " simulate this path; Scenario.realIo can allow it (RealIo.allow(\"" + apiName
                    + "\")) or report it"
                    + " instead");
        }
    }

    /** Whether {@code what} is for a file system's open jar: a read or the close of its file, or its path as it closes. */
    private static boolean readsOrClosesJar(StackWalker.StackFrame zipfs, String what) {
        return what.contains("FileDispatcherImpl.")
                ? !what.contains("write") && !what.contains("truncate") && !what.contains("force")
                : zipfs.getMethodName().equals("removeFileSystem"); // It asks for its jar's real path, and no more.
    }

    /**
     * Classes whose work is told of by their own name and not by the native that it gets to first, which isn't the same on every
     * machine. JNDI's DNS client looks its server up and then opens a socket, and the name may be in this JVM's cache, from
     * an earlier run. The attach API looks for the host's JVMs by files, or by natives of Windows' own.
     */
    private static final Map<String, RealIo.Kind> NAMED_WHOLE = Map.of(
            "com.sun.jndi.dns.DnsClient", RealIo.Kind.DNS,
            "com.sun.tools.attach.VirtualMachine", RealIo.Kind.PROCESS);

    /** The natives behind {@code InetAddress}, and the methods that reach them. */
    private static final Map<String, String> ADDRESSES = Map.of(
            "lookupAllHostAddr", "getAllByName",
            "getHostByAddr", "getHostName",
            "getLocalHostName", "getLocalHost",
            "isReachable0", "isReachable");

    /**
     * A native's name for the message: {@code InetAddress}'s are in one class where the host has IPv6 and in another where it
     * hasn't, and what a run ends with is the same on both.
     */
    static String named(String nativeMethod) {
        for (String of : List.of("java.net.Inet4AddressImpl.", "java.net.Inet6AddressImpl.")) {
            String method = nativeMethod.startsWith(of) ? ADDRESSES.get(nativeMethod.substring(of.length())) : null;
            if (method != null) {
                return "java.net.InetAddress." + method;
            }
        }
        return nativeMethod;
    }

    /** Those of determino's classes that programs call by another name than {@code ...Rt}. */
    private static final Set<String> ANSWER = Set.of(
            "nz.rd.determino.internal.jdk.Bridges",
            "nz.rd.determino.internal.jdk.DeterministicSecureRandom",
            "nz.rd.determino.internal.jdk.Reflection",
            "nz.rd.determino.internal.sandbox.Jul",
            "nz.rd.determino.internal.sandbox.JvmGlobals",
            "nz.rd.determino.internal.sandbox.Logs",
            "nz.rd.determino.internal.sandbox.OwnMethods",
            "nz.rd.determino.internal.sandbox.RunObjectInputStream");

    /**
     * Determino's classes that ask the host for determino on a run's thread: for the classes and resources of the class
     * path, for what it says itself, and for the JDK's own beans. They do no work of the program's: none calls code that a
     * program gave. Any other class of determino's with nothing of the program's above it runs a thread or a hook of the
     * program's that is the JDK's code alone.
     */
    private static final Set<String> OWN = Set.of(
            "nz.rd.determino.internal.sandbox.Program",
            "nz.rd.determino.internal.sandbox.ClassPath",
            "nz.rd.determino.internal.sandbox.ClassPathUrls",
            "nz.rd.determino.internal.sandbox.HostRt",
            "nz.rd.determino.internal.sandbox.BeansRt");

    /** One of {@link #OWN} or a class in it, or a class loader that a run's classes come from. */
    static boolean asksForItself(Class<?> c) {
        String name = c.getName();
        int nested = name.indexOf('$');
        return OWN.contains(nested < 0 ? name : name.substring(0, nested)) || ClassLoader.class.isAssignableFrom(c);
    }

    /**
     * Whether a class of determino's is one whose methods answer the program's calls ({@code FilesRt}). They give some to
     * the JDK, such as a call about a path of another file system, and were they trusted here as the rest of determino is,
     * such a call could reach the host. {@code RealIoGuardTest} looks for one that this doesn't know.
     */
    static boolean answersPrograms(String c) {
        return ANSWER.contains(c)
                || c.startsWith("nz.rd.determino.internal.sandbox.") && c.endsWith("Rt") && !OWN.contains(c);
    }

    /**
     * JDK code whose files are the host's description of itself (the management beans, container metrics reading
     * /proc and /sys): what it reads is the host machine's state, whatever native call reads it. Not the diagnostic
     * bean, whose files are those it writes: a dump of the heap or of the threads, where the program says.
     */
    private static boolean describesHost(String c) {
        if (c.equals("com.sun.management.internal.HotSpotDiagnostic")) {
            return false;
        }
        return c.startsWith("java.lang.management.")
                || c.startsWith("sun.management.")
                || c.startsWith("com.sun.management.")
                || c.startsWith("jdk.internal.platform.");
    }

    /**
     * Class loading: the JDK's class loaders reading the class path or the JDK's image (deterministic, and nothing
     * anyone outside can see), the JDK loading one of its own native libraries ({@code BootLoader.loadLibrary}, from a
     * JDK class's initialiser), and the JDK's policy finding what it grants to a class of the class path. A program's own
     * class loader, or its {@code System.loadLibrary}, isn't this; nor is ServiceLoader or ResourceBundle, which read what
     * the program's loader names (a file of the class path is opened by {@code ClassPathUrls}, for determino).
     */
    private static boolean loading(StackWalker.StackFrame fr) {
        String c = fr.getClassName();
        String m = fr.getMethodName();
        return c.equals("jdk.internal.loader.BuiltinClassLoader")
                || c.equals("jdk.internal.loader.URLClassPath")
                || c.startsWith("jdk.internal.loader.URLClassPath$")
                || (c.equals("jdk.internal.loader.BootLoader") && m.equals("loadLibrary"))
                || (c.equals("java.lang.ClassLoader") && m.equals("loadClass"))
                // javac looking for the classes that a source names, on its class path and in the JDK's image. Not the
                // sources it is given, nor what it writes.
                || c.equals("com.sun.tools.javac.code.ClassFinder")
                || c.startsWith("com.sun.tools.javac.file.Locations")
                || c.equals("com.sun.tools.javac.file.JavacFileManager") && m.equals("getClassLoader")
                // A permission check: where the checked class came from, a path of the class path, in its full form.
                || (c.equals("sun.security.provider.PolicyFile") && m.equals("canonicalizeCodebase"))
                || JDK_CONFIG.contains(c + "." + m)
                || JDK_PARTS.contains(c + "." + m)
                // A JDK class's initialiser (JceSecurity reading the crypto policy, InetAddress loading libnet): once
                // per JVM, on whichever thread gets there first, so failing would make a run depend on what ran before.
                || m.equals("<clinit>");
    }

    /**
     * The JDK reading its own configuration, once per JVM: its file under {@code ${java.home}/conf}, and a file the
     * host JVM's own -D flag names, if it has one ({@code java.xml.config.file}, {@code java.security.properties},
     * {@code java.util.logging.config.file}): the host JVM's configuration, shared with it and every run. Add one
     * only after checking it reads nothing else, such as the user's home directory.
     */
    private static final Set<String> JDK_CONFIG = Set.of(
            "jdk.xml.internal.SecuritySupport.readConfig", // conf/jaxp.properties (JAXP factories)
            "java.util.logging.LogManager.readPrimordialConfiguration", // conf/logging.properties
            "sun.net.NetProperties.loadDefaultProperties", // conf/net.properties
            "com.sun.naming.internal.VersionHelper.getJavaHomeConfStream", // conf/jndi.properties (JNDI)
            "java.security.Security.initialize"); // conf/security/java.security

    /**
     * The JDK reading a part of itself that a program asks for without a path: the same in every run, as its classes are.
     * Each only reads. Add one only after checking that, and that no path of the program's gets to it.
     */
    private static final Set<String> JDK_PARTS = Set.of(
            "jdk.internal.module.SystemModuleFinders.ofSystem", // lib/modules, or modules/ (ModuleFinder.ofSystem)
            // lib/security/cacerts, or the file that the host JVM's own -Djavax.net.ssl.trustStore names (SSLContext,
            // TrustManagerFactory). A run's property isn't the host's, so a program can't name one.
            "sun.security.ssl.TrustStoreManager.getTrustedCerts");

    private static String describe(RealIo.Kind kind) {
        return switch (kind) {
            case FILES -> "the host's files";
            case NETWORK -> "the host's network";
            case DNS -> "the host's resolver";
            case PROCESS -> "the host's processes";
            case NATIVE_CODE -> "native code";
            case HOST -> "the host machine's state";
            default -> kind.toString();
        };
    }
}
