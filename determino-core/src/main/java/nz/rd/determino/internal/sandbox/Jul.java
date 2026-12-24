package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.function.Function;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.jdk.ResourceBundleAccess;

/**
 * What {@code java.util.logging}'s copy inside a run ({@code Program.isLogging}) calls where the JDK's reaches the
 * JDK's internals or the host JVM ({@code SiteRewriter}): each process has its own {@code LogManager}, root logger,
 * levels, handlers and configuration, and none of it is the host's. The copy doesn't register itself as the JDK's
 * {@code System.Logger} backend, nor redirect the JDK's bootstrap loggers: the JDK's own code outside keeps logging
 * to the host's {@code java.util.logging}.
 */
public final class Jul {
    private Jul() {}

    /**
     * {@code getClass().getName()} in the copy: the JDK class's own name, which its configuration's keys are made of,
     * and which a copy shows ({@link Program#isCopy}).
     */
    public static String className(Class<?> c) {
        return c.getName();
    }

    /**
     * A stack frame's class name, as the copy's caller inference compares it ({@code "java.util.logging.Logger"}): a
     * copy's frames show the JDK's name.
     */
    public static String frameClassName(StackWalker.StackFrame f) {
        return f.getClassName();
    }

    /**
     * {@code SurrogateLogger.isFilteredFrame}: whether a frame is logging's own machinery, not the caller a record
     * names as its source. The JDK's prefixes, and the sandbox's own frames between the program and the copy (its
     * hooks, and the helpers it adds to the program's classes).
     */
    public static boolean isFilteredFrame(StackWalker.StackFrame f) {
        if (f.getMethodName().startsWith("$determino$")) {
            return true;
        }
        try {
            if (System.Logger.class.isAssignableFrom(f.getDeclaringClass())) {
                return true;
            }
        } catch (UnsupportedOperationException e) {
            // A walker without the classes: by name only.
        }
        String name = frameClassName(f);
        return name.startsWith("java.util.logging.")
                || name.startsWith("sun.util.logging.")
                || name.startsWith("jdk.internal.logger.")
                || name.startsWith("java.lang.invoke.MethodHandle")
                || name.startsWith("java.security.AccessController")
                || name.startsWith("sun.rmi.runtime.Log")
                || name.startsWith("nz.rd.determino.") && !name.startsWith("nz.rd.determino.internal.guest.");
    }

    private static final String SIMPLE_FORMAT = "java.util.logging.SimpleFormatter.format";
    private static final String DEFAULT_FORMAT = "%1$tb %1$td, %1$tY %1$tl:%1$tM:%1$tS %1$Tp %2$s%n%4$s: %5$s%6$s%n";

    /**
     * {@code SurrogateLogger.getSimpleFormat}: {@code SimpleFormatter}'s format, from the process's system property,
     * else its logging configuration's (through {@code configured}), else the JDK's default; a property that isn't a
     * format is ignored, as the JDK ignores it.
     */
    public static String simpleFormat(Function<String, String> configured) {
        String fallback = configured == null ? null : configured.apply(SIMPLE_FORMAT);
        if (fallback == null) {
            fallback = DEFAULT_FORMAT;
        }
        String format = Engine.current() == null ? null : SystemRt.propertyNow(SIMPLE_FORMAT, null);
        if (format != null) {
            try {
                String.format(
                        format,
                        java.time.ZonedDateTime.of(2000, 1, 1, 0, 0, 0, 0, java.time.ZoneOffset.UTC),
                        "",
                        "",
                        "",
                        "",
                        "");
            } catch (IllegalArgumentException e) {
                format = null;
            }
        }
        return format != null ? format : fallback;
    }

    /** The JDK's {@code logging.properties} as it ships, comments aside: a console handler on the root, at INFO. */
    static final String DEFAULT_CONFIGURATION =
            """
            handlers= java.util.logging.ConsoleHandler
            .level= INFO
            java.util.logging.FileHandler.pattern = %h/java%u.log
            java.util.logging.FileHandler.limit = 50000
            java.util.logging.FileHandler.count = 1
            java.util.logging.FileHandler.maxLocks = 100
            java.util.logging.FileHandler.formatter = java.util.logging.XMLFormatter
            java.util.logging.ConsoleHandler.level = INFO
            java.util.logging.ConsoleHandler.formatter = java.util.logging.SimpleFormatter
            com.xyz.foo.level = SEVERE
            """;

    /**
     * {@code LogManager.getConfigurationFileName()}'s answer, on its way to being opened: if it is the installation's
     * own ({@code ${java.home}/conf/logging.properties}) and the node's disk hasn't one, the JDK's is put there first,
     * as part of the installation (not a step). A file named by {@code java.util.logging.config.file} is the program's.
     */
    public static String configurationFile(String name) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        Nodes.Node n = m == null ? null : m.world.nodes.node(c);
        String home = n == null ? null : n.propertiesNow().getProperty("java.home");
        if (name != null && home != null && Disks.norm(name).equals(Disks.norm(home + "/conf/logging.properties"))) {
            m.world.disks.provideIfAbsent(
                    n.diskHost,
                    Disks.norm(name),
                    DEFAULT_CONFIGURATION.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return name;
    }

    /** A logger {@code System.getLogger} gave whose {@code java.util.logging} logger isn't made yet ({@link LoggingStart}). */
    public interface Deferred {
        /** Makes it. */
        void make();

        /** Starts {@code java.util.logging}, which makes it. */
        void start();
    }

    /** Whether {@code logger} is put off; if not, the caller makes it now ({@link LoggingStart#defer}). */
    public static boolean defer(Deferred logger) {
        Ctx c = Engine.current();
        return c != null && LoggingStart.of(Machine.of(c), c).defer(c, logger);
    }

    /** Whether {@code logger}, put off, still is ({@link LoggingStart#pending}). */
    public static boolean pending(Deferred logger) {
        Ctx c = Engine.current();
        return c != null && LoggingStart.of(Machine.of(c), c).pending(c, logger);
    }

    /** {@link LoggingStart#enter}. */
    public static boolean enter() {
        Ctx c = Engine.current();
        return c != null && LoggingStart.of(Machine.of(c), c).enter(c);
    }

    /** {@link LoggingStart#entered}, if {@code unstepped}, {@link #enter}'s answer. */
    public static void entered(boolean unstepped) {
        if (unstepped) {
            Ctx c = Engine.current();
            LoggingStart.of(Machine.of(c), c).entered(c);
        }
    }

    /** {@code System.getProperty} in the copy. */
    public static String property(String name) {
        Ctx c = Engine.current();
        return c == null
                ? SystemRt.propertyNow(name, null)
                : LoggingStart.of(Machine.of(c), c).property(name);
    }

    /** {@code Runtime.addShutdownHook} in the copy: {@code LogManager}'s. */
    public static void addShutdownHook(Runtime r, Thread hook) {
        Ctx c = Engine.current();
        if (c == null || !LoggingStart.of(Machine.of(c), c).addShutdownHook(hook)) {
            ProcessRt.addShutdownHook(r, hook);
        }
    }

    private static final ResourceBundleAccess BUNDLES = Jul::bundle;

    /** {@code SharedSecrets.getJavaUtilResourceBundleAccess()}, for the copy's {@code Level} and {@code Logger}. */
    public static ResourceBundleAccess resourceBundleAccess() {
        return BUNDLES;
    }

    /** {@code ResourceBundle.getBundle(baseName)}, called in the copy of a class of the JDK's: as that class would find it. */
    public static ResourceBundle ownBundle(String baseName, String internalName) throws ClassNotFoundException {
        Class<?> jdk = Class.forName(internalName.replace('/', '.'), false, ClassLoader.getSystemClassLoader());
        return bundle(baseName, JvmGlobals.locale_getDefault(), jdk.getModule());
    }

    private static volatile MethodHandle getBundle;

    /**
     * The JDK's own lookup of a bundle for a module. The copy's classes are in the run's unnamed module, not
     * {@code java.logging}: the JDK's level names ({@code sun.util.logging.resources.logging}) are looked up in
     * {@code java.logging}, as the JDK's code would.
     */
    private static ResourceBundle bundle(String baseName, Locale locale, Module module) {
        if (baseName.startsWith("sun.util.logging.resources.") && module.getClassLoader() instanceof Program.Loader) {
            module = java.util.logging.Logger.class.getModule();
        }
        try {
            MethodHandle h = getBundle;
            if (h == null) {
                java.lang.invoke.MethodHandles.Lookup trusted = Rt.trustedLookup();
                Class<?> secrets = Class.forName("jdk.internal.access.SharedSecrets");
                Class<?> access = Class.forName("jdk.internal.access.JavaUtilResourceBundleAccess");
                Object real = trusted.findStatic(
                                secrets, "getJavaUtilResourceBundleAccess", MethodType.methodType(access))
                        .invoke();
                h = trusted.findVirtual(
                                access,
                                "getBundle",
                                MethodType.methodType(ResourceBundle.class, String.class, Locale.class, Module.class))
                        .bindTo(real);
                getBundle = h;
            }
            return (ResourceBundle) h.invoke(baseName, locale, module);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
