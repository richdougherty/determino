package examples.env;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;

/**
 * A program setting what a JVM keeps in statics of its own (a URL stream handler factory, default proxy selector,
 * time zone, standard streams...), and reading them back. Each run's are its own: none reaches the host's JVM.
 */
public final class HostStatics {
    private HostStatics() {}

    /** A handler for {@code run:} URLs whose content is the URL itself. */
    static final class RunHandler extends URLStreamHandler {
        @Override
        protected URLConnection openConnection(URL u) {
            return new URLConnection(u) {
                @Override
                public void connect() {}

                @Override
                public InputStream getInputStream() {
                    return new java.io.ByteArrayInputStream(("content of " + url).getBytes(StandardCharsets.UTF_8));
                }
            };
        }
    }

    private static String read(URL u) throws IOException {
        try (InputStream in = u.openStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Sets a factory as embedded Tomcat does, makes {@code run:} URLs every way, and tries to set another. */
    public static String urlFactory() throws Exception {
        URL.setURLStreamHandlerFactory(p -> p.equals("run") ? new RunHandler() : null);
        String a = read(new URL("run://a/1"));
        String b = read(new URL("run", "b", "/2"));
        String c = read(new URL("run", "c", 80, "/3"));
        String d = read(URI.create("run://d/4").toURL());
        String e = read(new URL(new URL("run://e/"), "5"));
        String again;
        try {
            URL.setURLStreamHandlerFactory(p -> null);
            again = "set twice";
        } catch (Error err) {
            again = err.getMessage();
        }
        return String.join("; ", a, b, c, d, e, again, new URL("file:/x").getProtocol());
    }

    static final class RunProxies extends java.net.ProxySelector {
        @Override
        public java.util.List<java.net.Proxy> select(URI uri) {
            return java.util.List.of(java.net.Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, java.net.SocketAddress sa, IOException e) {}
    }

    static final class RunCache extends java.net.ResponseCache {
        @Override
        public java.net.CacheResponse get(URI uri, String method, java.util.Map<String, java.util.List<String>> headers) {
            return null;
        }

        @Override
        public java.net.CacheRequest put(URI uri, URLConnection conn) {
            return null;
        }
    }

    static final class RunAuthenticator extends java.net.Authenticator {}

    /** The process's proxy, from its properties, with a port that isn't a number: the default port, as the JDK's selector has it. */
    public static String badProxyPort() throws Exception {
        System.setProperty("http.proxyHost", "x");
        System.setProperty("http.proxyPort", "abc");
        return java.net.ProxySelector.getDefault().select(new URI("http://example.com/")).toString();
    }

    /** What the run starts with, then sets each networking default and reads it back. */
    public static String networkDefaults() throws Exception {
        String before = "before: proxies " + (java.net.ProxySelector.getDefault() instanceof RunProxies) + " cookies " + java.net.CookieHandler.getDefault()
                + " cache " + java.net.ResponseCache.getDefault() + " auth " + java.net.Authenticator.getDefault() + " follow "
                + java.net.HttpURLConnection.getFollowRedirects() + " jar caches " + URLConnection.getDefaultUseCaches("jar") + " ttl "
                + java.security.Security.getProperty("networkaddress.cache.ttl");
        java.net.ProxySelector proxies = new RunProxies();
        java.net.CookieManager cookies = new java.net.CookieManager();
        java.net.ResponseCache cache = new RunCache();
        java.net.Authenticator auth = new RunAuthenticator();
        javax.net.ssl.HostnameVerifier verifier = (host, session) -> true;
        java.net.ProxySelector.setDefault(proxies);
        java.net.CookieHandler.setDefault(cookies);
        java.net.ResponseCache.setDefault(cache);
        java.net.Authenticator.setDefault(auth);
        javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier(verifier);
        java.net.HttpURLConnection.setFollowRedirects(false);
        URLConnection.setDefaultUseCaches("jar", false);
        java.security.Security.setProperty("networkaddress.cache.ttl", "7");
        String after = "after: " + (java.net.ProxySelector.getDefault() == proxies) + " " + (java.net.CookieHandler.getDefault() == cookies) + " "
                + (java.net.ResponseCache.getDefault() == cache) + " " + (java.net.Authenticator.getDefault() == auth) + " "
                + (javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier() == verifier) + " follow "
                + java.net.HttpURLConnection.getFollowRedirects() + " jar caches " + URLConnection.getDefaultUseCaches("jar") + " ttl "
                + java.security.Security.getProperty("networkaddress.cache.ttl");
        return before + "; " + after;
    }

    /** Sets the standard streams: output to a buffer, input from bytes; the input is empty before. */
    public static String streams() throws Exception {
        java.io.PrintStream original = System.out;
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(buffer, true, StandardCharsets.UTF_8));
        System.out.print("captured");
        System.setOut(original);
        System.err.println("to the run's output");
        int empty = System.in.read();
        System.setIn(new java.io.ByteArrayInputStream(new byte[] {42}));
        return "out " + buffer.toString(StandardCharsets.UTF_8) + ", in " + empty + " then " + System.in.read();
    }

    /** Leaves its own stream in place of System.out and System.err, and a default handler. */
    public static String leaveStreamsAndHandler() {
        System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        System.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {});
        return "left";
    }

    public static String addProvider() {
        java.security.Security.addProvider(new java.security.Provider("Run", "1", "the run's") {});
        return "added";
    }

    /** What a JVM keeps for all its code, behind a method that sets it or gives the one to change. */
    public static String jvmWide(String what) throws Exception {
        switch (what) {
            case "Preferences.userRoot" -> java.util.prefs.Preferences.userRoot().node("of-a-run").put("k", "v");
            case "Introspector.setBeanInfoSearchPath" -> java.beans.Introspector.setBeanInfoSearchPath(new String[] {"of.a.run"});
            case "NamingManager.setInitialContextFactoryBuilder" ->
                javax.naming.spi.NamingManager.setInitialContextFactoryBuilder(e -> null);
            case "RMISocketFactory.setSocketFactory" ->
                java.rmi.server.RMISocketFactory.setSocketFactory(java.rmi.server.RMISocketFactory.getDefaultSocketFactory());
            case "IIORegistry.deregisterAll" ->
                javax.imageio.spi.IIORegistry.getDefaultInstance().deregisterAll(javax.imageio.spi.ImageWriterSpi.class);
            case "UIManager.put" -> javax.swing.UIManager.put("of.a.run", "v");
            case "KeyboardFocusManager.setCurrentKeyboardFocusManager" ->
                java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(new java.awt.DefaultKeyboardFocusManager() {});
            case "ToolTipManager.setInitialDelay" -> javax.swing.ToolTipManager.sharedInstance().setInitialDelay(3);
            case "FlightRecorder.getFlightRecorder" -> jdk.jfr.FlightRecorder.getFlightRecorder().getRecordings();
            case "new Recording" -> new jdk.jfr.Recording().close();
            case "AudioSystem.getMixerInfo" -> javax.sound.sampled.AudioSystem.getMixerInfo();
            case "FileSystem.getFileStores" -> java.nio.file.FileSystems.getDefault().getFileStores();
            case "a FileChannel on standard output or error" ->
                new java.io.FileOutputStream(java.io.FileDescriptor.out).getChannel();
            case "a FileChannel on standard input" -> new java.io.FileInputStream(java.io.FileDescriptor.in).getChannel();
            default -> throw new IllegalArgumentException(what);
        }
        return "done";
    }

    /** As a library does that has events of its own: it asks before it listens. */
    public static String flightRecorder() {
        if (jdk.jfr.FlightRecorder.isAvailable()) {
            jdk.jfr.FlightRecorder.addListener(new jdk.jfr.FlightRecorderListener() {});
        }
        return "available " + jdk.jfr.FlightRecorder.isAvailable() + ", initialized " + jdk.jfr.FlightRecorder.isInitialized();
    }

    /** What the JVM keeps once, its properties and its clocks, by reflection and by handles, and what a call then says. */
    public static String reflected() throws Throwable {
        java.util.Locale.class.getMethod("setDefault", java.util.Locale.class).invoke(null, java.util.Locale.JAPAN);
        var get = System.class.getMethod("getProperty", String.class);
        var lookup = java.lang.invoke.MethodHandles.lookup();
        var set = lookup.findStatic(System.class, "setProperty",
                java.lang.invoke.MethodType.methodType(String.class, String.class, String.class));
        String before = (String) set.invokeExact("of.a.run", "v");
        var nanos = lookup.unreflect(System.class.getMethod("nanoTime"));
        // Looked up, as code does that then doesn't call it.
        lookup.findStatic(java.beans.Introspector.class, "setBeanInfoSearchPath",
                java.lang.invoke.MethodType.methodType(void.class, String[].class));
        long now = System.nanoTime();
        return java.util.Locale.getDefault() + " " + get.invoke(null, "user.home") + " " + before + " "
                + System.getProperty("of.a.run") + " " + ((long) nanos.invokeExact() - now < 1_000_000)
                + " " + ((Long) System.class.getMethod("currentTimeMillis").invoke(null) - System.currentTimeMillis());
    }

    /** Methods whose usual calls are the run's, called by reflection: static ones and ones of an object. */
    public static String hooksReflected() throws Throwable {
        Object uuid = java.util.UUID.class.getMethod("randomUUID").invoke(null);
        Object random = Math.class.getMethod("random").invoke(null);
        Object processors = Runtime.class.getMethod("availableProcessors").invoke(Runtime.getRuntime());
        int threads = ((java.util.Map<?, ?>) Thread.class.getMethod("getAllStackTraces").invoke(null)).size();
        long t0 = System.nanoTime();
        Thread.class.getMethod("sleep", long.class).invoke(null, 3_600_000L);
        long hours = (System.nanoTime() - t0) / 3_600_000_000_000L;
        Object lock = new Object();
        boolean unlocked = false;
        try {
            Object.class.getMethod("notifyAll").invoke(lock);
        } catch (java.lang.reflect.InvocationTargetException e) {
            unlocked = e.getCause() instanceof IllegalMonitorStateException;
        }
        int viaHandle = (int) java.lang.invoke.MethodHandles.lookup()
                .findVirtual(Runtime.class, "availableProcessors", java.lang.invoke.MethodType.methodType(int.class))
                .invokeExact(Runtime.getRuntime());
        Object now = java.time.Instant.class.getMethod("now").invoke(null);
        Object today = java.time.LocalDate.class.getMethod("now", java.time.ZoneId.class).invoke(null, java.time.ZoneOffset.UTC);
        boolean clocks = now.equals(java.time.Instant.now()) && today.equals(java.time.LocalDate.now(java.time.ZoneOffset.UTC));
        return uuid + " " + random + " " + processors + " " + viaHandle + " " + threads + " " + hours + " " + unlocked + " " + clocks;
    }

    /** A setter that is refused, by reflection or a handle. */
    public static String refusedReflected(boolean handle) throws Throwable {
        String[] path = {"of.a.run"};
        if (handle) {
            java.lang.invoke.MethodHandles.lookup()
                    .findStatic(java.beans.Introspector.class, "setBeanInfoSearchPath",
                            java.lang.invoke.MethodType.methodType(void.class, String[].class))
                    .invoke(path);
        } else {
            java.beans.Introspector.class.getMethod("setBeanInfoSearchPath", String[].class).invoke(null, (Object) path);
        }
        return "done";
    }

    /** More that is refused, by reflection or a handle: a method that needs its object, a static one, a constructor. */
    public static String refusedReflected(String what, boolean handle) throws Throwable {
        var lookup = java.lang.invoke.MethodHandles.lookup();
        java.nio.file.Path p = java.nio.file.Path.of("/p");
        switch (what) {
            case "Runtime.exec" -> {
                var m = Runtime.class.getMethod("exec", String[].class);
                String[] command = {"true"};
                return "" + (handle ? lookup.unreflect(m).invoke(Runtime.getRuntime(), command)
                        : m.invoke(Runtime.getRuntime(), (Object) command));
            }
            case "java.nio.file.Files.readSymbolicLink" -> {
                var m = java.nio.file.Files.class.getMethod("readSymbolicLink", java.nio.file.Path.class);
                return "" + (handle ? lookup.unreflect(m).invoke(p) : m.invoke(null, p));
            }
            case "new Recording" -> {
                var c = jdk.jfr.Recording.class.getConstructor();
                return "" + (handle ? lookup.unreflectConstructor(c).invoke() : c.newInstance());
            }
            default -> throw new IllegalArgumentException(what);
        }
    }

    /** A StructuredTaskScope, a preview API, as either JDK makes one. */
    public static Object openAScope() throws Exception {
        Class<?> scope = Class.forName("java.util.concurrent.StructuredTaskScope");
        return Runtime.version().feature() < 25
                ? scope.getConstructor().newInstance()
                : scope.getMethod("open").invoke(null);
    }

    /** ImageIO's cache, as the program set it, and no terminal. */
    public static String imageCache() {
        String before = javax.imageio.ImageIO.getUseCache() + " " + javax.imageio.ImageIO.getCacheDirectory();
        javax.imageio.ImageIO.setUseCache(true);
        javax.imageio.ImageIO.setCacheDirectory(new java.io.File("/"));
        return before + ", then " + javax.imageio.ImageIO.getUseCache() + " " + javax.imageio.ImageIO.getCacheDirectory()
                + ", console " + System.console();
    }

    /** The JDK's logging: its root logger's level, set. */
    public static String rootLogger() {
        java.util.logging.Logger root = java.util.logging.Logger.getLogger("");
        String before = root.getLevel() + " " + root.getHandlers().length;
        root.setLevel(java.util.logging.Level.OFF);
        return before + ", then " + root.getLevel();
    }

    /** A handler of the program's own, which keeps what it is given. */
    static final class Kept extends java.util.logging.Handler {
        // Guarded by this: two threads logging at once both reach publish (the concurrent-use check reports it otherwise).
        final java.util.List<String> messages = new java.util.ArrayList<>();

        @Override
        public synchronized void publish(java.util.logging.LogRecord r) {
            if (isLoggable(r)) {
                messages.add(r.getLevel() + " " + r.getMessage() + " from " + r.getSourceClassName() + "." + r.getSourceMethodName());
            }
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }

    /**
     * Logging as a program does, on the JVM's defaults (the installation's configuration: a console handler on the
     * root at INFO, to System.err), with a handler and levels of its own; then the configuration read again.
     */
    public static String logging() throws IOException {
        java.util.logging.Logger log = java.util.logging.Logger.getLogger("app");
        log.info("hello {0}");
        Kept kept = new Kept();
        java.util.logging.Logger.getLogger("").addHandler(kept);
        log.fine("not seen");
        log.setLevel(java.util.logging.Level.FINE);
        kept.setLevel(java.util.logging.Level.ALL);
        log.fine("seen");
        java.util.logging.Logger.getGlobal().warning("global");
        java.util.logging.Logger.getAnonymousLogger().severe("anonymous");
        System.getLogger("system").log(System.Logger.Level.WARNING, "through System.Logger");
        java.util.logging.LogManager manager = java.util.logging.LogManager.getLogManager();
        manager.readConfiguration(new java.io.ByteArrayInputStream((".level = WARNING\nhandlers = \napp.level = SEVERE\n"
                + "java.util.logging.SimpleFormatter.format = %4$s %3$s %5$s%n\n").getBytes(StandardCharsets.UTF_8)));
        String after = java.util.logging.Logger.getLogger("").getLevel() + " " + java.util.logging.Logger.getLogger("").getHandlers().length
                + " app " + log.getLevel();
        log.warning("dropped");
        manager.updateConfiguration(k -> (o, n) -> k.equals("handlers") ? "java.util.logging.ConsoleHandler" : n);
        log.severe("after update");
        return kept.messages + "; " + after + "; " + java.util.logging.Logger.getLogger("").getHandlers().length;
    }

    /** The configuration file the program names, on its own disk. */
    public static String configFile() throws IOException {
        java.nio.file.Files.writeString(java.nio.file.Path.of("/home/guest/logging.properties"),
                "handlers = java.util.logging.ConsoleHandler\n.level = FINE\njava.util.logging.ConsoleHandler.level = FINE\n"
                + "java.util.logging.SimpleFormatter.format = [%4$s] %5$s%n\n");
        System.setProperty("java.util.logging.config.file", "/home/guest/logging.properties");
        java.util.logging.LogManager.getLogManager().readConfiguration();
        java.util.logging.Logger.getLogger("x").fine("fine, configured");
        return String.valueOf(java.util.logging.Logger.getLogger("").getLevel());
    }

    /** A FileHandler: its log (and lock) files on the node's own disk. */
    public static String fileHandler() throws IOException {
        java.util.logging.FileHandler h = new java.util.logging.FileHandler("/home/guest/app-%u.log");
        h.setFormatter(new java.util.logging.SimpleFormatter());
        java.util.logging.Logger log = java.util.logging.Logger.getLogger("file");
        log.setUseParentHandlers(false);
        log.addHandler(h);
        log.info("to the file");
        h.close();
        String content = java.nio.file.Files.readString(java.nio.file.Path.of("/home/guest/app-0.log"));
        return content.contains("INFO: to the file") + " " + java.nio.file.Files.exists(java.nio.file.Path.of("/home/guest/app-0.log.lck"));
    }

    /**
     * Two threads logging through the run's own root, its level and handlers set here: what another run (at the same
     * time, in the same JVM) sets is never seen.
     */
    public static String ownLevelsAndHandlers() throws InterruptedException {
        java.util.logging.Logger root = java.util.logging.Logger.getLogger("");
        Kept kept = new Kept();
        root.addHandler(kept);
        root.setLevel(java.util.logging.Level.FINEST);
        Runnable work = () -> {
            for (int i = 0; i < 20; i++) {
                java.util.logging.Logger.getLogger("w").finest("m");
                Thread.yield();
            }
        };
        Thread a = new Thread(work);
        Thread b = new Thread(work);
        a.start();
        b.start();
        a.join();
        b.join();
        return root.getLevel() + " " + root.getHandlers().length + " " + kept.messages.size();
    }
}
