package nz.rd.determino.internal.host;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import nz.rd.determino.internal.engine.SystemProperties;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Makes the few places where the JDK's own code (not the guest's, which the sandbox rewrites)
 * reads the wall clock or real randomness answer from the sandbox, on guest threads only:
 * <ul>
 *   <li>{@code System.currentTimeMillis()} and {@code System.nanoTime()} in the JDK's TLS
 *       ({@code sun.security.ssl}): session creation times, which a stateless session ticket seals
 *       into the bytes it sends, and the ticket key's id, seeded from {@code nanoTime};</li>
 *   <li>{@code System.currentTimeMillis()} in {@code Date}, the calendars, {@code SimpleDateFormat} and
 *       {@code ZipOutputStream} ({@code CLOCK_READERS});</li>
 *   <li>the JDK's default {@code SecureRandom} ({@code sun.security.jca.JCAUtil}): what ECDSA and
 *       RSA-PSS signatures draw their nonce from, and key and IV generation without an explicit
 *       {@code SecureRandom};</li>
 *   <li>the default time zone ({@code TimeZone.getDefaultRef}) and locale ({@code Locale.getDefault}), which the
 *       JDK's code takes where the program gives none ({@code Calendar}, {@code SimpleDateFormat},
 *       {@code String.format}, {@code toUpperCase()}): the run's ({@code Scenario.timeZone}, {@code locale});</li>
 *   <li>{@code System.lineSeparator()}, which the JDK's {@code println}, {@code newLine} and {@code %n} take: the run's
 *       {@code line.separator}, as it started.</li>
 * </ul>
 * With these, a TLS session in the sandbox replays byte for byte, session tickets included.
 *
 * <p>It also puts the real I/O checks into the JDK ({@link RealIoTraps}, {@link RealIoGuard}): a call in front of
 * each of the JDK's native methods that touch the outside world, which stops a run's thread that gets there.
 *
 * <p>It is a Java agent, rewriting those JDK classes in this JVM. Determino loads it on first use
 * by attaching to its own JVM from a helper process (the JDK prints a warning about a dynamically
 * loaded agent; {@code -XX:+EnableDynamicAgentLoading} silences it), or it can be loaded up front
 * with {@code -javaagent:determino-core.jar}. Off guest threads the rewritten code behaves exactly as
 * before. If the agent can't be loaded, the sandbox runs without it and says so once.
 */
public final class HostAgent {
    private HostAgent() {}

    private static final String BRIDGE = "nz/rd/determino/internal/hostbridge/HostBridge";
    /** How long the helper process that loads the agent may take. */
    private static final long ATTACH_TIMEOUT_SECONDS = 60;

    private static volatile Boolean installed;

    /**
     * What the JVM gave the agent. The JVM loads the agent class through the system class loader; determino may be
     * running from another loader, with its own copy of this class, which finds it with {@link #instrumentation()}.
     */
    private static volatile Instrumentation instrumentation;

    public static void premain(String args, Instrumentation inst) {
        instrumentation = inst;
    }

    public static void agentmain(String args, Instrumentation inst) {
        instrumentation = inst;
    }

    /** The agent's Instrumentation: this copy's, or else the system class loader's copy's; null if not loaded. */
    private static Instrumentation instrumentation() throws ReflectiveOperationException {
        Instrumentation inst = instrumentation;
        if (inst != null) {
            return inst;
        }
        Class<?> agent;
        try {
            agent = Class.forName(HostAgent.class.getName(), false, ClassLoader.getSystemClassLoader());
        } catch (ClassNotFoundException e) {
            return null;
        }
        if (agent == HostAgent.class) {
            return null;
        }
        Field f = agent.getDeclaredField("instrumentation");
        f.setAccessible(true);
        return (Instrumentation) f.get(null);
    }

    /** Whether {@link #ensureInstalled} has run to the end, in place or not: after that, calling it again does nothing. */
    public static boolean attempted() {
        return installed != null;
    }

    /** Installs the rewriting once per JVM; true if it is in place. */
    public static boolean ensureInstalled() {
        Boolean done = installed;
        if (done != null) {
            return done;
        }
        synchronized (HostAgent.class) {
            if (installed == null) {
                nz.rd.determino.internal.engine.Log.say("starts: puts its agent into this JVM");
                boolean ok;
                try {
                    ok = install();
                } catch (Throwable t) {
                    // Its stack too: a VerifyError's says which method and why, which "+ t" alone does not.
                    System.err.println("determino: running without the host agent (no real I/O checks inside the JDK; "
                            + "the JDK's TLS clock and default SecureRandom stay real, so TLS bytes won't replay exactly): "
                            + t);
                    t.printStackTrace(System.err);
                    ok = false;
                }
                installed = ok;
                nz.rd.determino.internal.engine.Log.say(ok ? "ready" : "goes on without its agent");
            }
            return installed;
        }
    }

    /** Guards {@link #loaded}: apart from {@link #ensureInstalled}'s lock, which {@link HostUnsafe} must not wait for. */
    private static final Object LOADING = new Object();

    /** Why the agent couldn't be loaded, once that is known; then it isn't tried again. */
    private static Exception loadFailure;

    /**
     * The agent's Instrumentation, loading the agent into this JVM first if it isn't (and only that: the JDK's classes
     * are rewritten by {@link #ensureInstalled}); null if it can't be loaded. {@link HostUnsafe} asks for it.
     */
    static Instrumentation loaded() {
        synchronized (LOADING) {
            try {
                Instrumentation inst = instrumentation();
                if (inst != null || loadFailure != null) {
                    return inst;
                }
                attach();
                inst = instrumentation();
                if (inst == null) {
                    throw new IllegalStateException("the agent did not start");
                }
                return inst;
            } catch (Exception e) {
                loadFailure = e;
                return null;
            }
        }
    }

    private static boolean install() throws Exception {
        Instrumentation inst = loaded();
        if (inst == null) {
            synchronized (LOADING) {
                throw loadFailure;
            }
        }
        // The bridge goes into the boot loader, so that java.base can call it. Defined there directly, not from a jar
        // appended to the boot class path: then the JVM warns that class data sharing is only for the boot loader's
        // classes (FirstUseTest). Not again if another copy of determino (another loader's) put it there.
        List<String> boot = List.of(BRIDGE, BRIDGE + "$Spi", BRIDGE + "$Dispatching", Escapes.MARKS);
        if (HostUnsafe.available()) {
            for (String c : boot) {
                if (!inBootLoader(c)) {
                    HostUnsafe.defineInBootLoader(c.replace('/', '.'), classBytes(c));
                }
            }
        } else {
            Path bootJar = Files.createTempFile("determino-hostbridge", ".jar");
            bootJar.toFile().deleteOnExit();
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(bootJar))) {
                for (String c : boot) {
                    out.putNextEntry(new java.util.jar.JarEntry(c + ".class"));
                    out.write(classBytes(c));
                    out.closeEntry();
                }
            }
            inst.appendToBootstrapClassLoaderSearch(new java.util.jar.JarFile(bootJar.toFile()));
        }
        Class<?> bridge = Class.forName(BRIDGE.replace('/', '.'), true, null);
        inst.redefineModule(
                Object.class.getModule(), Set.of(bridge.getModule()), Map.of(), Map.of(), Set.of(), Map.of());
        // A jar a run opens as a file system is made read-only (FilesRt).
        ModuleLayer.boot()
                .findModule("jdk.zipfs")
                .ifPresent(zipfs -> inst.redefineModule(
                        zipfs,
                        Set.of(),
                        Map.of(),
                        Map.of("jdk.nio.zipfs", Set.of(HostAgent.class.getModule())),
                        Set.of(),
                        Map.of()));
        set(bridge, "clock", (LongSupplier) HostAgent::guestMillis);
        set(bridge, "nanos", (LongSupplier) HostAgent::guestNanos);
        set(bridge, "random", (Supplier<SecureRandom>) HostAgent::guestRandom);
        set(bridge, "zone", (Supplier<java.util.TimeZone>) nz.rd.determino.internal.sandbox.JvmGlobals::hostZone);
        set(bridge, "lineSeparatorOfRun", (Supplier<String>)
                nz.rd.determino.internal.sandbox.SystemRt::runLineSeparator);
        set(bridge, "inRun", (BooleanSupplier) () -> nz.rd.determino.internal.engine.Engine.current() != null);
        // A lambda's hidden class, as the JDK's factory returns it: named for the run. Its way loads nothing
        // (the JVM is defining a class then): what it needs is loaded here, first.
        nz.rd.determino.internal.sandbox.LinkageRt.warm();
        readPolicy();
        set(bridge, "lambdaNamer", (java.util.function.UnaryOperator<Class<?>>)
                nz.rd.determino.internal.sandbox.LinkageRt::nameLambda);
        set(bridge, "locale", (java.util.function.Function<java.util.Locale.Category, java.util.Locale>)
                nz.rd.determino.internal.sandbox.JvmGlobals::hostLocale);
        set(bridge, "identityString", (java.util.function.BiFunction<Object, String, String>)
                nz.rd.determino.internal.sandbox.HostRt::identityString);
        set(bridge, "identityHash", (java.util.function.ToIntFunction<Object>)
                nz.rd.determino.internal.sandbox.HostRt::hostIdentityHashCode);

        set(bridge, "connections", (java.util.function.UnaryOperator<java.net.URLConnection>)
                nz.rd.determino.internal.sandbox.ClassPathUrls::opened);
        set(bridge, "loaderUrls", (java.util.function.Consumer<java.net.URL>)
                nz.rd.determino.internal.sandbox.ClassPathUrls::searched);
        set(bridge, "copyVisible", (java.util.function.BiPredicate<Class<?>, ClassLoader>)
                nz.rd.determino.internal.sandbox.Program::copyVisible);
        // java.io's locks: the run's, for the streams a run makes (IoLocks).
        set(bridge, "ioMade", (java.util.function.Consumer<Object>)
                nz.rd.determino.internal.sandbox.HostRt::ioLockMade);
        set(bridge, "ioLock", (java.util.function.Consumer<Object>) nz.rd.determino.internal.sandbox.HostRt::ioLock);
        set(bridge, "ioUnlock", (java.util.function.Consumer<Object>)
                nz.rd.determino.internal.sandbox.HostRt::ioUnlock);
        IoLocks.install(inst);
        if (PosixPaths.needed()) {
            // Windows: a run's java.io.File and java.nio.file paths are POSIX's, as Linux's and macOS's are.
            set(bridge, "runUserDir", (Supplier<String>)
                    () -> nz.rd.determino.internal.sandbox.SystemRt.getProperty("user.dir", "/"));
            nz.rd.determino.internal.sandbox.RunFileSystem.hostIs(java.nio.file.FileSystems.getDefault());
            set(bridge, "runFileSystem", (Supplier<java.nio.file.FileSystem>)
                    nz.rd.determino.internal.sandbox.RunFileSystem::get);
            set(bridge, "posixPaths", (BooleanSupplier) () -> nz.rd.determino.internal.engine.Engine.current() != null);
            PosixPaths posix = new PosixPaths(bridge);
            inst.addTransformer(posix, true);
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (PosixPaths.wanted(c.getName().replace('.', '/')) && inst.isModifiableClass(c)) {
                    try {
                        inst.retransformClasses(c);
                    } catch (VerifyError | java.lang.instrument.UnmodifiableClassException e) {
                        System.err.println("determino: host agent could not instrument " + c.getName() + ": " + e);
                    }
                }
            }
        }
        inst.addTransformer(new Rewrite(), true);
        // Classes others make in a run (a library's generated classes, proxies): named as the run's copies.
        inst.addTransformer(nz.rd.determino.internal.sandbox.Program.OTHERS_CLASSES, false);
        List<Class<?>> loaded = new ArrayList<>();
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (Rewrite.wanted(c.getName().replace('.', '/')) && inst.isModifiableClass(c)) {
                loaded.add(c);
            }
        }
        for (Class<?> c : loaded) {
            try {
                inst.retransformClasses(c);
            } catch (VerifyError e) {
                // One by one: a class the transformer can't retransform (another JDK's bytecode) must not cost
                // the whole agent, and its name is the one thing worth saying.
                System.err.println("determino: host agent could not instrument " + c.getName() + ": " + e);
            }
        }
        try {
            long t = System.nanoTime();
            RealIoTraps traps = new RealIoTraps();
            inst.addTransformer(traps, true);
            traps.retransformLoaded(inst);
            java.util.function.BiConsumer<String, String> check = RealIoGuard::check;
            check.accept("FILES", "warm-up"); // load and link the check's classes before it is armed
            set(bridge, "realIoCheck", check);
            if (SystemProperties.flag(SystemProperties.DEBUG_HOST_AGENT, false)) {
                System.err.println("determino: real I/O checks in " + traps.callerCount() + " JDK classes, in "
                        + (System.nanoTime() - t) / 1_000_000 + " ms");
            }
        } catch (Throwable t) {
            System.err.println(
                    "determino: running without real I/O checks (the host agent could not put them into the JDK): "
                            + t);
        }
        String escapes = Escapes.file();
        if (escapes != null) {
            Escapes.install(inst, Class.forName(Escapes.MARKS.replace('/', '.'), true, null), Path.of(escapes));
        }
        return true;
    }

    /**
     * Has the JDK read its security policy now (JDK 23 and earlier): {@code conf/security/java.policy}, and the user's own
     * {@code ~/.java.policy}. It does once per JVM, at the first permission check on whatever thread. In a run that would
     * be real I/O, which ends it, and only the first run of a JVM (logback's start is one that checks).
     */
    @SuppressWarnings("removal")
    private static void readPolicy() {
        try {
            java.security.AccessController.checkPermission(new RuntimePermission("getClassLoader"));
        } catch (java.security.AccessControlException e) {
            // Denied, as nearly everything is by default: the policy has been read.
        }
    }

    private static boolean inBootLoader(String internalName) {
        try {
            Class.forName(internalName.replace('/', '.'), false, null);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static void set(Class<?> bridge, String field, Object value) throws ReflectiveOperationException {
        Field f = bridge.getField(field);
        f.set(null, value);
    }

    // On a run's thread, the run's; elsewhere, the host's (HostRt decides).

    private static long guestMillis() {
        return nz.rd.determino.internal.sandbox.HostRt.hostMillis();
    }

    private static long guestNanos() {
        return nz.rd.determino.internal.sandbox.HostRt.hostNanos();
    }

    private static SecureRandom guestRandom() {
        return nz.rd.determino.internal.sandbox.HostRt.hostSecureRandom();
    }

    private static byte[] classBytes(String internalName) throws IOException {
        try (InputStream in = HostAgent.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
            if (in == null) {
                throw new IOException("no " + internalName);
            }
            return in.readAllBytes();
        }
    }

    /** Loads this class as an agent into this JVM, from a helper JVM (a JVM may not attach to itself). */
    private static void attach() throws Exception {
        Path agentJar = Files.createTempFile("determino-agent", ".jar");
        agentJar.toFile().deleteOnExit();
        Manifest m = new Manifest();
        m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        m.getMainAttributes().putValue("Agent-Class", HostAgent.class.getName());
        m.getMainAttributes().putValue("Premain-Class", HostAgent.class.getName());
        m.getMainAttributes().putValue("Can-Retransform-Classes", "true");
        m.getMainAttributes().putValue("Can-Redefine-Classes", "true");
        // The agent class itself is found on the class path this JVM already has.
        new JarOutputStream(Files.newOutputStream(agentJar), m).close();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // Its output goes to a file, not a pipe: a helper that hangs must not block the read of its output.
        Path log = Files.createTempFile("determino-attach", ".log");
        try {
            Process p = new ProcessBuilder(
                            java,
                            "-cp",
                            System.getProperty("java.class.path"),
                            HostAgentAttach.class.getName(),
                            Long.toString(ProcessHandle.current().pid()),
                            agentJar.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile())
                    .start();
            if (!p.waitFor(ATTACH_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException(
                        "attach timed out: the helper process loading the agent did not finish in "
                                + ATTACH_TIMEOUT_SECONDS
                                + " s (load it up front with -javaagent:determino-core.jar instead): "
                                + new String(Files.readAllBytes(log)).trim());
            }
            if (p.exitValue() != 0) {
                throw new IllegalStateException("attach failed: " + new String(Files.readAllBytes(log)).trim());
            }
        } finally {
            Files.deleteIfExists(log);
        }
    }

    /** Points the JDK's TLS clock reads and its default SecureRandom at the bridge. */
    static final class Rewrite implements ClassFileTransformer {
        static boolean wanted(String className) {
            return className != null
                    && (className.startsWith("sun/security/ssl/")
                            || CLOCK_READERS.contains(className)
                            || className.equals("sun/security/jca/JCAUtil")
                            || className.equals("com/sun/crypto/provider/SunJCE")
                            || OWN_RANDOMS.contains(className)
                            || className.equals("java/util/TimeZone")
                            || className.equals("java/util/Locale")
                            || className.equals("java/lang/System")
                            // Object.toString, and Module.toString's System.identityHashCode: the identity hash
                            // in text, the run's as hashCode() is (Names).
                            || className.equals("java/lang/Object")
                            || className.equals("java/lang/Module")
                            // A lambda's class as the JDK makes it: named for the run on its way out of the factory.
                            || className.equals("java/lang/invoke/InnerClassLambdaMetafactory")
                            || URL_HANDLERS.contains(className)
                            || className.equals(URL_CLASS_PATH)
                            || className.equals(VERIFY_ACCESS)
                            || className.equals(PROXY_BUILDER)
                            // The machine's DNS servers, for JNDI's DNS provider: a run's machine has none.
                            || className.equals(RESOLVER)
                            || PACKAGE_CHECKERS.contains(className));
        }

        /** Where a {@code URLClassLoader} looks: told of each URL as it is first looked in. */
        private static final String URL_CLASS_PATH = "jdk/internal/loader/URLClassPath";

        /** The handlers of the URLs a class path's files have: what they open is told apart ({@code ClassPathUrls}). */
        private static final Set<String> URL_HANDLERS =
                Set.of("sun/net/www/protocol/file/Handler", "sun/net/www/protocol/jar/Handler");

        /**
         * Where the JDK asks whether a class or a loader sees a type, before it links a method handle, a reflective call or a
         * proxy: by the name the type shows. A copy shows the JDK's name, by which the loader finds the JDK's own class.
         */
        private static final String VERIFY_ACCESS = "sun/invoke/util/VerifyAccess";

        private static final String PROXY_BUILDER = "java/lang/reflect/Proxy$ProxyBuilder";

        private static final String RESOLVER = "sun/net/dns/ResolverConfigurationImpl";

        /**
         * JDK 25's java.text classes that take a fast path for a format of their own package
         * ({@code getClass().getPackageName().equals("java.text")}), calling package-private methods it overrides
         * ({@code format(Date, Format.StringBuf, FieldPosition)}). A run's copy of {@code SimpleDateFormat}
         * (racyJdkText) shows the JDK's name and package but can't override a package-private method of the JDK's,
         * so the JDK's own threw "Subclasses should override this method". Here they ask
         * {@code HostBridge.jdkPackageName}, which gives a copy no package: the path any other subclass takes. JDK 21's
         * have no such check.
         */
        private static final Set<String> PACKAGE_CHECKERS = Set.of(
                "java/text/Format", "java/text/DateFormat", "java/text/NumberFormat", "java/text/SimpleDateFormat");

        /**
         * JDK classes that make a {@code new SecureRandom()} of their own rather than ask {@code JCAUtil}: a cipher's
         * nonce, a key store's salt and IV, DSA's parameters. (SunJCE keeps one for the JVM, which generates secret keys:
         * its {@code getRandom} is wrapped as JCAUtil's are.)
         */
        private static final Set<String> OWN_RANDOMS = Set.of(
                "com/sun/crypto/provider/ChaCha20Cipher",
                "com/sun/crypto/provider/TlsRsaPremasterSecretGenerator",
                "sun/security/pkcs12/PKCS12KeyStore",
                "sun/security/provider/DSAParameterGenerator",
                "sun/security/provider/KeyProtector",
                "sun/security/provider/certpath/OCSPNonceExtension");

        /**
         * JDK classes outside TLS whose own code reads {@code System.currentTimeMillis()} for "now", where the program
         * asks for it: a new Date or Calendar, the century of a two-digit year, a zone's current offset, a zip entry's
         * default time, a cached resource bundle's age, a currency's cutover. (Not the zone files' parsing, whose
         * results are cached for the whole JVM: {@code ZoneInfoFile} reads the host's clock once, at its initialisation.)
         */
        private static final Set<String> CLOCK_READERS = Set.of(
                "java/util/Date",
                "java/util/GregorianCalendar",
                "java/util/JapaneseImperialCalendar",
                "java/text/SimpleDateFormat",
                "sun/util/calendar/AbstractCalendar",
                "sun/util/calendar/Gregorian",
                "sun/util/calendar/JulianCalendar",
                "sun/util/calendar/LocalGregorianCalendar",
                "sun/util/calendar/ZoneInfo",
                "sun/util/locale/provider/CalendarProviderImpl",
                "java/util/zip/ZipOutputStream",
                // A cached bundle's load time and expiry (a Control's getTimeToLive), and a currency's cutover date.
                "java/util/ResourceBundle",
                "java/util/Currency",
                "javax/imageio/ImageIO");

        @Override
        public byte[] transform(
                Module module,
                ClassLoader loader,
                String className,
                Class<?> redefined,
                ProtectionDomain domain,
                byte[] bytes) {
            if (!wanted(className)) {
                return null;
            }
            try {
                boolean jca = className.equals("sun/security/jca/JCAUtil")
                        || className.equals("com/sun/crypto/provider/SunJCE");
                boolean ownRandoms = OWN_RANDOMS.contains(className);
                boolean zone = className.equals("java/util/TimeZone");
                boolean locale = className.equals("java/util/Locale");
                boolean sys = className.equals("java/lang/System");
                // ImageIO's cache is a file in the host's temporary directory: on a run's thread getUseCache says
                // false (its IRETURN is wrapped below, straight-line: no branch, so no frame to place).
                boolean image = className.equals("javax/imageio/ImageIO");
                boolean resolver = className.equals(RESOLVER);
                boolean lambdaFactory = className.equals("java/lang/invoke/InnerClassLambdaMetafactory");
                boolean moduleClass = className.equals("java/lang/Module");
                boolean packageChecks = PACKAGE_CHECKERS.contains(className);
                ClassReader reader = new ClassReader(bytes);
                ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
                boolean[] changed = new boolean[1];
                reader.accept(
                        new ClassVisitor(Opcodes.ASM9, writer) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String name, String desc, String sig, String[] exceptions) {
                                MethodVisitor mv = super.visitMethod(access, name, desc, sig, exceptions);
                                boolean looksIn = className.equals(URL_CLASS_PATH)
                                        && name.equals("getLoader")
                                        && desc.startsWith("(Ljava/net/URL;");
                                boolean wrapConnection = URL_HANDLERS.contains(className)
                                        && name.equals("openConnection")
                                        && desc.endsWith(")Ljava/net/URLConnection;");
                                boolean wrapReturn = jca && desc.endsWith(")Ljava/security/SecureRandom;");
                                // The default zone and locale, where the JDK's own code asks for them: the run's.
                                boolean wrapZone =
                                        zone && name.equals("getDefaultRef") && desc.equals("()Ljava/util/TimeZone;");
                                // setDefaultZone, which getDefaultRef calls before returning: its body reads the
                                // host's zone (a native: the host machine's state), so on a run's thread it answers
                                // the run's and reads nothing, rather than reading and having its answer replaced.
                                boolean wrapSetZone =
                                        zone && name.equals("setDefaultZone") && desc.equals("()Ljava/util/TimeZone;");
                                boolean seesType = className.equals(VERIFY_ACCESS)
                                        // The second is its name on JDK 25.
                                        && (name.equals("isTypeVisible") || name.equals("ensureTypeVisible"))
                                        && desc.equals("(Ljava/lang/Class;Ljava/lang/Class;)Z");
                                boolean ensuresVisible = className.equals(PROXY_BUILDER)
                                        && name.equals("ensureVisible")
                                        && desc.equals("(Ljava/lang/ClassLoader;Ljava/lang/Class;)V")
                                        && (access & Opcodes.ACC_STATIC) != 0;
                                boolean dnsServers = resolver
                                        && (name.equals("nameservers") || name.equals("searchlist"))
                                        && desc.equals("()Ljava/util/List;");
                                boolean imageCache = image && name.equals("getUseCache") && desc.equals("()Z");
                                boolean wrapLocale = locale
                                        && name.equals("getDefault")
                                        && (desc.equals("()Ljava/util/Locale;")
                                                || desc.equals("(Ljava/util/Locale$Category;)Ljava/util/Locale;"));
                                // The line separator, where the JDK's own code asks for it (println, newLine,
                                // %n): the run's, as its line.separator property started.
                                boolean wrapLineSeparator =
                                        sys && name.equals("lineSeparator") && desc.equals("()Ljava/lang/String;");
                                // spinInnerClass returns the hidden class it made, named with an address
                                // (Owner$$Lambda/0x...): the run names it on the way out.
                                boolean wrapLambda = lambdaFactory
                                        && name.equals("spinInnerClass")
                                        && desc.equals("()Ljava/lang/Class;");
                                // Object.toString: the class's name and the identity hash, in text where hashCode() is
                                // the run's; its answer, with the object, goes by the bridge.
                                boolean identityString = className.equals("java/lang/Object")
                                        && name.equals("toString")
                                        && desc.equals("()Ljava/lang/String;");
                                return new MethodVisitor(Opcodes.ASM9, mv) {
                                    @Override
                                    public void visitCode() {
                                        super.visitCode();
                                        if (looksIn) {
                                            changed[0] = true;
                                            super.visitVarInsn(
                                                    Opcodes.ALOAD, (access & Opcodes.ACC_STATIC) != 0 ? 0 : 1);
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "loaderUrl",
                                                    "(Ljava/net/URL;)V",
                                                    false);
                                        }
                                        if (seesType || ensuresVisible) {
                                            changed[0] = true;
                                            Label body = new Label();
                                            super.visitVarInsn(Opcodes.ALOAD, 0);
                                            super.visitVarInsn(Opcodes.ALOAD, 1);
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    seesType ? "copyVisible" : "copyVisibleTo",
                                                    desc.substring(0, desc.length() - 1) + "Z",
                                                    false);
                                            super.visitJumpInsn(Opcodes.IFEQ, body);
                                            if (seesType) {
                                                super.visitInsn(Opcodes.ICONST_1);
                                                super.visitInsn(Opcodes.IRETURN);
                                            } else {
                                                super.visitInsn(Opcodes.RETURN);
                                            }
                                            super.visitLabel(body);
                                            String first = seesType ? "java/lang/Class" : "java/lang/ClassLoader";
                                            super.visitFrame(
                                                    Opcodes.F_NEW,
                                                    2,
                                                    new Object[] {first, "java/lang/Class"},
                                                    0,
                                                    new Object[0]);
                                        }
                                        if (dnsServers) {
                                            // Its body reads the host's /etc/resolv.conf, or asks Windows.
                                            changed[0] = true;
                                            Label body = new Label();
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC, BRIDGE, "dnsServers", "()Ljava/util/List;", false);
                                            super.visitInsn(Opcodes.DUP);
                                            super.visitJumpInsn(Opcodes.IFNULL, body);
                                            super.visitInsn(Opcodes.ARETURN);
                                            super.visitLabel(body);
                                            super.visitFrame(
                                                    Opcodes.F_NEW,
                                                    1,
                                                    new Object[] {RESOLVER},
                                                    1,
                                                    new Object[] {"java/util/List"});
                                            super.visitInsn(Opcodes.POP);
                                        }
                                        if (wrapSetZone) {
                                            changed[0] = true;
                                            Label body = new Label();
                                            super.visitInsn(Opcodes.ACONST_NULL);
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "timeZone",
                                                    "(Ljava/util/TimeZone;)Ljava/util/TimeZone;",
                                                    false);
                                            super.visitInsn(Opcodes.DUP);
                                            super.visitJumpInsn(Opcodes.IFNULL, body);
                                            super.visitInsn(Opcodes.ARETURN);
                                            super.visitLabel(body);
                                            // The frame at the branch target, where the zone (null) is still on the
                                            // stack.
                                            super.visitFrame(Opcodes.F_NEW, 0, new Object[0], 1, new Object[] {
                                                "java/util/TimeZone"
                                            });
                                            super.visitInsn(Opcodes.POP);
                                        }
                                    }

                                    @Override
                                    public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                                        if (packageChecks
                                                && op == Opcodes.INVOKEVIRTUAL
                                                && owner.equals("java/lang/Class")
                                                && n.equals("getPackageName")
                                                && d.equals("()Ljava/lang/String;")) {
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "jdkPackageName",
                                                    "(Ljava/lang/Class;)Ljava/lang/String;",
                                                    false);
                                        } else if (moduleClass
                                                && op == Opcodes.INVOKESTATIC
                                                && owner.equals("java/lang/System")
                                                && n.equals("identityHashCode")
                                                && d.equals("(Ljava/lang/Object;)I")) {
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "identityHashCode",
                                                    "(Ljava/lang/Object;)I",
                                                    false);
                                        } else if (!jca
                                                && !zone
                                                && !locale
                                                && !sys
                                                && op == Opcodes.INVOKESTATIC
                                                && owner.equals("java/lang/System")
                                                && (n.equals("currentTimeMillis") || n.equals("nanoTime"))
                                                && d.equals("()J")) {
                                            changed[0] = true;
                                            super.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, n, "()J", false);
                                        } else if (ownRandoms
                                                && op == Opcodes.INVOKESPECIAL
                                                && owner.equals("java/security/SecureRandom")
                                                && n.equals("<init>")
                                                && d.equals("()V")) {
                                            // NEW, DUP, <init>: the one left on the stack, wrapped.
                                            changed[0] = true;
                                            super.visitMethodInsn(op, owner, n, d, itf);
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "secureRandom",
                                                    "(Ljava/security/SecureRandom;)Ljava/security/SecureRandom;",
                                                    false);
                                        } else {
                                            super.visitMethodInsn(op, owner, n, d, itf);
                                        }
                                    }

                                    @Override
                                    public void visitInsn(int op) {
                                        if (imageCache && op == Opcodes.IRETURN) {
                                            // getUseCache's answer, and the run's: on a run's thread the cache is off
                                            // (its file is in the host's temporary directory), so v & !inRun.
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC, BRIDGE, "imageIOUseCache", "()Z", false);
                                            super.visitInsn(Opcodes.ICONST_1);
                                            super.visitInsn(Opcodes.IXOR);
                                            super.visitInsn(Opcodes.IAND);
                                        }
                                        if (wrapLambda && op == Opcodes.ARETURN) {
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "lambdaClass",
                                                    "(Ljava/lang/Class;)Ljava/lang/Class;",
                                                    false);
                                        }
                                        if (wrapConnection && op == Opcodes.ARETURN) {
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "connection",
                                                    "(Ljava/net/URLConnection;)Ljava/net/URLConnection;",
                                                    false);
                                        }
                                        if (wrapReturn && op == Opcodes.ARETURN) {
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "secureRandom",
                                                    "(Ljava/security/SecureRandom;)Ljava/security/SecureRandom;",
                                                    false);
                                        }
                                        if (wrapLineSeparator && op == Opcodes.ARETURN) {
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "lineSeparator",
                                                    "(Ljava/lang/String;)Ljava/lang/String;",
                                                    false);
                                        }
                                        if (identityString && op == Opcodes.ARETURN) {
                                            changed[0] = true;
                                            super.visitVarInsn(Opcodes.ALOAD, 0);
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "identityToString",
                                                    "(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/String;",
                                                    false);
                                        }
                                        if (wrapZone && op == Opcodes.ARETURN) {
                                            changed[0] = true;
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "timeZone",
                                                    "(Ljava/util/TimeZone;)Ljava/util/TimeZone;",
                                                    false);
                                        }
                                        if (wrapLocale && op == Opcodes.ARETURN) {
                                            changed[0] = true;
                                            if (desc.startsWith("()")) {
                                                super.visitInsn(Opcodes.ACONST_NULL);
                                            } else {
                                                super.visitVarInsn(Opcodes.ALOAD, 0);
                                            }
                                            super.visitMethodInsn(
                                                    Opcodes.INVOKESTATIC,
                                                    BRIDGE,
                                                    "locale",
                                                    "(Ljava/util/Locale;Ljava/util/Locale$Category;)Ljava/util/Locale;",
                                                    false);
                                        }
                                        super.visitInsn(op);
                                    }
                                };
                            }
                        },
                        // Expanded: a hook that branches (the zone's, ImageIO's cache) adds a frame, and frames read
                        // compressed can't be written beside one that is expanded ("StackMapTable error: bad offset").
                        ClassReader.EXPAND_FRAMES);
                if (!changed[0]) {
                    return null;
                }
                String dump =
                        System.getProperty(nz.rd.determino.internal.engine.SystemProperties.DEBUG_DUMP_TRANSFORMED);
                if (dump != null) {
                    // For debugging a transformation the JVM's verifier refuses: the bytes as made.
                    try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(
                            java.nio.file.Path.of(dump, className.replace('/', '.') + ".class"))) {
                        out.write(writer.toByteArray());
                    } catch (java.io.IOException e) {
                        System.err.println("determino: could not dump " + className + ": " + e);
                    }
                }
                return writer.toByteArray();
            } catch (Throwable t) {
                System.err.println("determino: host agent could not rewrite " + className + ": " + t);
                return null;
            }
        }
    }
}
