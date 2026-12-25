package nz.rd.determino.internal.sandbox;

import java.net.URI;
import java.net.URL;
import java.net.URLStreamHandler;
import java.net.URLStreamHandlerFactory;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * What a JVM keeps in statics of its own that a program may set: a node's own, one for each process. Set in the
 * host's JVM, the run's objects would stay there after the run, and the host (or the next run) would call the run's
 * code with them, on its own threads; and no two runs could each set one. The program's calls to the JDK's setters
 * and getters come here instead ({@code SiteRewriter}).
 *
 * <p>Outside a run (no thread of one) nothing is kept: the getters answer as the JDK's defaults would.
 */
public final class JvmGlobals {
    /** {@code URL.setURLStreamHandlerFactory}'s, and the handlers it gave, by protocol (empty: none). */
    private URLStreamHandlerFactory urlFactory;

    private final Map<String, Optional<URLStreamHandler>> urlHandlers = new HashMap<>();

    /** The process, whose properties say its zone and locale ({@code user.timezone}, {@code user.language}...). */
    private final Nodes.Node process;
    /** The default time zone, and locale (for each category), once read from the properties or set. */
    private java.util.TimeZone zone;

    private Locale locale;
    private Locale displayLocale;
    private Locale formatLocale;

    /** The defaults set (networking, JAAS login configuration, policy), even to null; else the JDK's. */
    private final Map<String, Object> defaults = new HashMap<>();

    /** {@code ImageIO}'s cache: kept to answer the program, and never used, as the cache is a file on the host's disk. */
    private boolean imageCache;

    private java.io.File imageCacheDirectory;
    private Boolean followRedirects;
    private Boolean defaultUseCaches;
    private final Map<String, Boolean> defaultUseCachesBy = new HashMap<>();
    /** {@code Security.setProperty}'s, over the JDK's. */
    private final Map<String, String> security = new HashMap<>();
    /** {@code System.setOut}, {@code setErr}, {@code setIn}'s; {@code System.in} is empty until set. */
    private java.io.PrintStream out;

    private java.io.PrintStream err;
    private java.io.InputStream in;

    private final java.util.List<javax.management.MBeanServer> mbeanServers = new java.util.ArrayList<>();

    JvmGlobals(Nodes.Node process) {
        this.process = process;
    }

    /** The calling thread's process's; null for code no run controls. */
    static JvmGlobals current() {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        Nodes.Node n = m == null ? null : m.world.nodes.node(c);
        if (n == null) {
            return null;
        }
        Nodes.Node process = n.process != null ? n.process : n;
        if (process.globals == null) {
            process.globals = new JvmGlobals(process);
        }
        return process.globals;
    }

    // ---- URL stream handlers ----

    private static final Op READ_URL_FACTORY =
            Op.use("look for a URL stream handler", "the URL stream handler factory");

    /**
     * {@code URL.setURLStreamHandlerFactory}: the process's factory, never the JVM's. Once per process, as in a JVM
     * ({@code Error: factory already defined}); each run (and each node) may set its own.
     */
    @InsteadOf("java.net.URL.setURLStreamHandlerFactory")
    public static void url_setURLStreamHandlerFactory(URLStreamHandlerFactory factory) {
        JvmGlobals g = current();
        if (g == null) {
            return;
        }
        CrossingsRt.all(); // A volatile field of the JDK's.
        SystemRt.share(Op.change("set the URL stream handler factory", Op.ANYTHING)); // Read as those below are.
        if (g.urlFactory != null) {
            throw new Error("factory already defined");
        }
        g.urlFactory = factory;
        g.urlHandlers.clear();
    }

    /**
     * The process's factory's handler for {@code protocol}, as the JDK would ask it (once per protocol, never for
     * {@code file} or {@code jrt}); null if none was set or it has none: the JDK's own then.
     */
    public static URLStreamHandler urlHandler(String protocol) {
        SystemRt.reads(READ_URL_FACTORY);
        JvmGlobals g = current();
        if (g == null || g.urlFactory == null || protocol == null) {
            return null;
        }
        String p = protocol.toLowerCase(Locale.ROOT);
        if (p.equals("file") || p.equals("jrt")) {
            return null;
        }
        Optional<URLStreamHandler> h = g.urlHandlers.get(p);
        if (h == null) {
            h = Optional.ofNullable(g.urlFactory.createURLStreamHandler(p));
            g.urlHandlers.put(p, h);
        }
        return h.orElse(null);
    }

    /**
     * {@code new URL(context, spec)} (and {@code new URL(spec)}, with no context): the handler to make it with, the
     * process's for the spec's protocol; null where the JDK's would be used (the context's, or its own).
     */
    public static URLStreamHandler urlHandler(URL context, String spec) {
        String p = protocolOf(spec);
        if (p == null || context != null && p.equalsIgnoreCase(context.getProtocol())) {
            return null;
        }
        return urlHandler(p);
    }

    /** {@code URL.of(uri, handler)}: with no handler, the process's for the scheme. */
    @InsteadOf("java.net.URL.of")
    public static URL url_of(URI uri, URLStreamHandler handler) throws java.net.MalformedURLException {
        return URL.of(uri, handler != null ? handler : uri.isAbsolute() ? urlHandler(uri.getScheme()) : null);
    }

    /** {@code URI.toURL()}: as {@code URL.of(uri, null)}. */
    @InsteadOf("java.net.URI#toURL")
    public static URL uri_toURL(URI uri) throws java.net.MalformedURLException {
        return url_of(uri, null);
    }

    /** The protocol of a URL's spec, as {@code URL}'s constructor finds it (lower case); null if it has none. */
    static String protocolOf(String spec) {
        if (spec == null) {
            return null;
        }
        int limit = spec.length();
        while (limit > 0 && spec.charAt(limit - 1) <= ' ') {
            limit--;
        }
        int start = 0;
        while (start < limit && spec.charAt(start) <= ' ') {
            start++;
        }
        if (spec.regionMatches(true, start, "url:", 0, 4)) {
            start += 4;
        }
        for (int i = start; i < limit; i++) {
            char c = spec.charAt(i);
            if (c == '/') {
                return null;
            }
            if (c == ':') {
                return i > start && validProtocol(spec, start, i)
                        ? spec.substring(start, i).toLowerCase(Locale.ROOT)
                        : null;
            }
        }
        return null;
    }

    private static boolean validProtocol(String s, int from, int to) {
        if (!Character.isLetter(s.charAt(from))) {
            return false;
        }
        for (int i = from + 1; i < to; i++) {
            char c = s.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '.' && c != '+' && c != '-') {
                return false;
            }
        }
        return true;
    }

    // ---- the default time zone, locale and charset ----

    /**
     * The process's default zone, as {@code TimeZone.getDefaultRef} has it (shared: not to be changed): set, or else
     * from {@code user.timezone} when first asked for, as the JDK reads it; null outside a run.
     */
    static java.util.TimeZone zone() {
        JvmGlobals g = current();
        if (g == null) {
            return null;
        }
        if (g.zone == null) {
            SystemRt.reads(Op.use("read a system property", "system property user.timezone"));
            String id = g.process.propertiesNow().getProperty("user.timezone", "");
            g.zone = java.util.TimeZone.getTimeZone(id.isEmpty() ? "UTC" : id); // An unknown one is GMT, as in the JDK.
        }
        return g.zone;
    }

    /** The JDK's locales in one order, by their tags: the host's order is its JVM's. */
    @InsteadOf(value = "java.util.Locale.getAvailableLocales", in = InsteadOf.Code.ALL)
    public static java.util.Locale[] locale_getAvailableLocales() {
        java.util.Locale[] all = java.util.Locale.getAvailableLocales();
        java.util.Arrays.sort(
                all,
                java.util.Comparator.comparing(java.util.Locale::toLanguageTag)
                        .thenComparing(java.util.Locale::toString));
        return all;
    }

    /** The JDK's currencies in one order, by their codes, as {@link #locale_getAvailableLocales}. */
    @InsteadOf(value = "java.util.Currency.getAvailableCurrencies", in = InsteadOf.Code.ALL)
    public static java.util.Set<java.util.Currency> currency_getAvailableCurrencies() {
        java.util.List<java.util.Currency> all = new java.util.ArrayList<>(java.util.Currency.getAvailableCurrencies());
        all.sort(java.util.Comparator.comparing(java.util.Currency::getCurrencyCode));
        return new java.util.LinkedHashSet<>(all);
    }

    /** The calling process: its id is its node's, as {@code RuntimeMXBean} gives it, never the host's. */
    @InsteadOf(value = "java.lang.ProcessHandle.current", in = InsteadOf.Code.ALL)
    public static ProcessHandle processHandle_current() {
        Ctx c = Engine.current();
        return c == null
                ? ProcessHandle.current()
                : new nz.rd.determino.internal.jdk.RunProcess(
                        Machine.of(c).world.nodes.node(c).pid);
    }

    /** The process's default locale for {@code category} (null: {@code Locale.getDefault()}); null outside a run. */
    static Locale locale(Locale.Category category) {
        JvmGlobals g = current();
        if (g == null) {
            return null;
        }
        if (g.locale == null) {
            // As the JDK reads them, at its start: from the properties the process started with.
            java.util.Properties p = g.process.initialProperties;
            g.locale = locale(p, "");
            g.displayLocale = p.getProperty("user.language.display") != null ? locale(p, ".display") : g.locale;
            g.formatLocale = p.getProperty("user.language.format") != null ? locale(p, ".format") : g.locale;
        }
        return category == null ? g.locale : category == Locale.Category.DISPLAY ? g.displayLocale : g.formatLocale;
    }

    private static Locale locale(java.util.Properties p, String suffix) {
        Locale.Builder b = new Locale.Builder();
        try {
            b.setLanguage(p.getProperty("user.language" + suffix, "en"));
            b.setScript(p.getProperty("user.script" + suffix, ""));
            b.setRegion(p.getProperty("user.country" + suffix, ""));
            b.setVariant(p.getProperty("user.variant" + suffix, ""));
        } catch (java.util.IllformedLocaleException e) {
            // What was well formed, as far as it went.
        }
        return b.build();
    }

    /** For the host agent: the JDK's own reads of the default zone, on a run's thread; null elsewhere. */
    public static java.util.TimeZone hostZone() {
        SystemRt.reads(READ_ZONE);
        return zone();
    }

    /** For the host agent: the JDK's own reads of the default locale, on a run's thread; null elsewhere. */
    public static Locale hostLocale(Locale.Category category) {
        SystemRt.reads(READ_LOCALE);
        return locale(category);
    }

    // The JDK's own code reads these with no step (a String.format, a println: too many for one), and the search is
    // told
    // (SystemRt.reads). What sets one, which programs do once if at all, is a step on anything: then a search has the
    // thread that reads it come before and after.
    private static final Op READ_ZONE = Op.use("read the default time zone", "the default time zone");
    private static final Op SET_ZONE = Op.change("set the default time zone", Op.ANYTHING);
    private static final Op READ_LOCALE = Op.use("read the default locale", "the default locale");
    private static final Op READ_STREAM = Op.use("read System.in, out or err", "System.in, out and err");
    private static final Op SET_STREAM = Op.change("set System.in, out or err", Op.ANYTHING);
    private static final Op SET_LOCALE = Op.change("set the default locale", Op.ANYTHING);

    @InsteadOf(value = "java.util.TimeZone.getDefault", in = InsteadOf.Code.ALL)
    public static java.util.TimeZone timeZone_getDefault() {
        SystemRt.shareInOrder(READ_ZONE, "the default time zone");
        java.util.TimeZone z = zone();
        return (java.util.TimeZone) (z != null ? z : java.util.TimeZone.getDefault()).clone();
    }

    /** {@code TimeZone.setDefault}: the process's (null: back to {@code user.timezone}'s). */
    @InsteadOf(value = "java.util.TimeZone.setDefault", in = InsteadOf.Code.ALL)
    public static void timeZone_setDefault(java.util.TimeZone zone) {
        SystemRt.shareInOrder(SET_ZONE, "the default time zone");
        JvmGlobals g = current();
        if (g != null) {
            g.zone = zone == null ? null : (java.util.TimeZone) zone.clone();
        }
    }

    @InsteadOf(value = "java.time.ZoneId.systemDefault", in = InsteadOf.Code.ALL)
    public static java.time.ZoneId zoneId_systemDefault() {
        SystemRt.shareInOrder(READ_ZONE, "the default time zone");
        java.util.TimeZone z = zone();
        return z != null ? z.toZoneId() : java.time.ZoneId.systemDefault();
    }

    @InsteadOf(value = "java.util.Locale.getDefault", in = InsteadOf.Code.ALL)
    public static Locale locale_getDefault() {
        SystemRt.shareInOrder(READ_LOCALE, "the default locale");
        Locale l = locale(null);
        return l != null ? l : Locale.getDefault();
    }

    @InsteadOf(value = "java.util.Locale.getDefault", in = InsteadOf.Code.ALL)
    public static Locale locale_getDefault(Locale.Category category) {
        java.util.Objects.requireNonNull(category);
        SystemRt.shareInOrder(READ_LOCALE, "the default locale");
        Locale l = locale(category);
        return l != null ? l : Locale.getDefault(category);
    }

    /** {@code Locale.setDefault(locale)}: the process's, for every category. */
    @InsteadOf(value = "java.util.Locale.setDefault", in = InsteadOf.Code.ALL)
    public static void locale_setDefault(Locale locale) {
        java.util.Objects.requireNonNull(locale, "Can't set default locale to NULL");
        SystemRt.shareInOrder(SET_LOCALE, "the default locale");
        JvmGlobals g = current();
        if (g != null) {
            locale(null);
            g.locale = g.displayLocale = g.formatLocale = locale;
        }
    }

    @InsteadOf(value = "java.util.Locale.setDefault", in = InsteadOf.Code.ALL)
    public static void locale_setDefault(Locale.Category category, Locale locale) {
        java.util.Objects.requireNonNull(category, "Category cannot be NULL");
        java.util.Objects.requireNonNull(locale, "Can't set default locale to NULL");
        SystemRt.shareInOrder(SET_LOCALE, "the default locale");
        JvmGlobals g = current();
        if (g != null) {
            locale(null);
            if (category == Locale.Category.DISPLAY) {
                g.displayLocale = locale;
            } else {
                g.formatLocale = locale;
            }
        }
    }

    /** The JDK's own, but the run is told where its memory is ({@link OffHeapNames#allocated}). */
    @InsteadOf(value = "java.nio.ByteBuffer.allocateDirect", in = InsteadOf.Code.ALL)
    public static java.nio.ByteBuffer byteBuffer_allocateDirect(int capacity) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocateDirect(capacity);
        nz.rd.determino.internal.engine.Ctx x = nz.rd.determino.internal.engine.Engine.current();
        if (x != null) {
            Machine.of(x).unsafe.offHeap.allocated(Handles.address(b), capacity);
        }
        return b;
    }

    /** {@code Charset.defaultCharset()}: UTF-8, as on a JDK since 18, whatever the host was started with. */
    @InsteadOf(value = "java.nio.charset.Charset.defaultCharset", in = InsteadOf.Code.ALL)
    public static java.nio.charset.Charset charset_defaultCharset() {
        return java.nio.charset.StandardCharsets.UTF_8;
    }

    // ---- the JDK's networking defaults ----

    private static void share(Op op, String what) {
        if (what.equals("HostnameVerifier")) { // A plain field of the JDK's.
            SystemRt.share(op);
        } else {
            SystemRt.shareInOrder(op, "the default " + what);
        }
    }

    private static Object getDefault(String what, java.util.function.Supplier<Object> jdks) {
        share(Op.use("read the JVM's default", "the default " + what), what);
        JvmGlobals g = current();
        return g != null && g.defaults.containsKey(what) ? g.defaults.get(what) : jdks.get();
    }

    private static void setDefault(String what, Object value) {
        share(Op.change("set the JVM's default", "the default " + what), what);
        JvmGlobals g = current();
        if (g != null) {
            g.defaults.put(what, value);
        }
    }

    /**
     * The process's proxy selector: until it sets one, the JDK's default's rules over the process's own properties
     * ({@code http.proxyHost}, {@code https.proxyHost}, their ports, {@code http.nonProxyHosts}), not the host JVM's,
     * whose proxies would send the run's requests (java.net.http's, OkHttp's) to a host that isn't in it.
     */
    @InsteadOf(value = "java.net.ProxySelector.getDefault", in = InsteadOf.Code.ALL)
    public static java.net.ProxySelector proxySelector_getDefault() {
        JvmGlobals g = current();
        if (g != null && !g.defaults.containsKey("ProxySelector")) {
            g.defaults.put("ProxySelector", new ProcessProxies());
        }
        return (java.net.ProxySelector) getDefault("ProxySelector", java.net.ProxySelector::getDefault);
    }

    private static final class ProcessProxies extends java.net.ProxySelector {
        @Override
        public java.util.List<java.net.Proxy> select(java.net.URI uri) {
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            String prefix = scheme.equals("https")
                    ? "https"
                    : scheme.equals("http") || scheme.equals("ws") || scheme.equals("wss") ? "http" : null;
            String host = prefix == null ? null : SystemRt.getProperty(prefix + ".proxyHost");
            if (host == null
                    || host.isEmpty()
                    || uri.getHost() != null
                            && excluded(
                                    uri.getHost(),
                                    SystemRt.getProperty("http.nonProxyHosts", "localhost|127.*|[::1]"))) {
                return java.util.List.of(java.net.Proxy.NO_PROXY);
            }
            int port = prefix.equals("https") ? 443 : 80;
            try {
                port = Integer.parseInt(SystemRt.getProperty(prefix + ".proxyPort", String.valueOf(port)));
            } catch (NumberFormatException e) {
                // Not a number: the default port, as the JDK's selector has it.
            }
            return java.util.List.of(new java.net.Proxy(
                    java.net.Proxy.Type.HTTP, java.net.InetSocketAddress.createUnresolved(host, port)));
        }

        private static boolean excluded(String host, String patterns) {
            for (String p : patterns.split("\\|")) {
                String glob = p.trim().toLowerCase(java.util.Locale.ROOT);
                if (!glob.isEmpty()
                        && host.toLowerCase(java.util.Locale.ROOT)
                                .matches(java.util.regex.Pattern.quote(glob).replace("*", "\\E.*\\Q"))) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void connectFailed(java.net.URI uri, java.net.SocketAddress sa, java.io.IOException e) {}
    }

    @InsteadOf(value = "java.net.ProxySelector.setDefault", in = InsteadOf.Code.ALL)
    public static void proxySelector_setDefault(java.net.ProxySelector ps) {
        setDefault("ProxySelector", ps);
    }

    @InsteadOf(value = "java.net.CookieHandler.getDefault", in = InsteadOf.Code.ALL)
    public static java.net.CookieHandler cookieHandler_getDefault() {
        return (java.net.CookieHandler) getDefault("CookieHandler", java.net.CookieHandler::getDefault);
    }

    @InsteadOf(value = "java.net.CookieHandler.setDefault", in = InsteadOf.Code.ALL)
    public static void cookieHandler_setDefault(java.net.CookieHandler handler) {
        setDefault("CookieHandler", handler);
    }

    @InsteadOf(value = "java.net.ResponseCache.getDefault", in = InsteadOf.Code.ALL)
    public static java.net.ResponseCache responseCache_getDefault() {
        return (java.net.ResponseCache) getDefault("ResponseCache", java.net.ResponseCache::getDefault);
    }

    @InsteadOf(value = "java.net.ResponseCache.setDefault", in = InsteadOf.Code.ALL)
    public static void responseCache_setDefault(java.net.ResponseCache cache) {
        setDefault("ResponseCache", cache);
    }

    @InsteadOf(value = "java.net.Authenticator.getDefault", in = InsteadOf.Code.ALL)
    public static java.net.Authenticator authenticator_getDefault() {
        return (java.net.Authenticator) getDefault("Authenticator", java.net.Authenticator::getDefault);
    }

    @InsteadOf(value = "java.net.Authenticator.setDefault", in = InsteadOf.Code.ALL)
    public static void authenticator_setDefault(java.net.Authenticator a) {
        setDefault("Authenticator", a);
    }

    @InsteadOf(value = "java.net.Authenticator.requestPasswordAuthentication", in = InsteadOf.Code.ALL)
    public static java.net.PasswordAuthentication authenticator_requestPasswordAuthentication(
            java.net.InetAddress address, int port, String protocol, String prompt, String scheme) {
        return authenticator_requestPasswordAuthentication(null, address, port, protocol, prompt, scheme);
    }

    @InsteadOf(value = "java.net.Authenticator.requestPasswordAuthentication", in = InsteadOf.Code.ALL)
    public static java.net.PasswordAuthentication authenticator_requestPasswordAuthentication(
            String host, java.net.InetAddress address, int port, String protocol, String prompt, String scheme) {
        return authenticator_requestPasswordAuthentication(
                host, address, port, protocol, prompt, scheme, null, java.net.Authenticator.RequestorType.SERVER);
    }

    @InsteadOf(value = "java.net.Authenticator.requestPasswordAuthentication", in = InsteadOf.Code.ALL)
    public static java.net.PasswordAuthentication authenticator_requestPasswordAuthentication(
            String host,
            java.net.InetAddress address,
            int port,
            String protocol,
            String prompt,
            String scheme,
            java.net.URL url,
            java.net.Authenticator.RequestorType type) {
        return authenticator_requestPasswordAuthentication(
                null, host, address, port, protocol, prompt, scheme, url, type);
    }

    /** The process's authenticator, not the host JVM's, where none is named; the JDK asks it under its lock. */
    @InsteadOf(value = "java.net.Authenticator.requestPasswordAuthentication", in = InsteadOf.Code.ALL)
    public static java.net.PasswordAuthentication authenticator_requestPasswordAuthentication(
            java.net.Authenticator named,
            String host,
            java.net.InetAddress address,
            int port,
            String protocol,
            String prompt,
            String scheme,
            java.net.URL url,
            java.net.Authenticator.RequestorType type) {
        java.net.Authenticator a = named != null ? named : authenticator_getDefault();
        if (a == null) {
            return null;
        }
        MonitorsRt.jdkEnter(a);
        try {
            return a.requestPasswordAuthenticationInstance(host, address, port, protocol, prompt, scheme, url, type);
        } finally {
            MonitorsRt.jdkExit(a);
        }
    }

    @InsteadOf(value = "javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier", in = InsteadOf.Code.ALL)
    public static javax.net.ssl.HostnameVerifier httpsURLConnection_getDefaultHostnameVerifier() {
        return (javax.net.ssl.HostnameVerifier)
                getDefault("HostnameVerifier", javax.net.ssl.HttpsURLConnection::getDefaultHostnameVerifier);
    }

    @InsteadOf(value = "javax.net.ssl.HttpsURLConnection.setDefaultHostnameVerifier", in = InsteadOf.Code.ALL)
    public static void httpsURLConnection_setDefaultHostnameVerifier(javax.net.ssl.HostnameVerifier v) {
        if (v == null) {
            throw new IllegalArgumentException("no default HostnameVerifier specified");
        }
        setDefault("HostnameVerifier", v);
    }

    @InsteadOf(value = "javax.net.ssl.SSLContext.getDefault", in = InsteadOf.Code.ALL)
    public static javax.net.ssl.SSLContext sslContext_getDefault() throws java.security.NoSuchAlgorithmException {
        JvmGlobals g = current();
        SystemRt.shareInOrder(Op.use("read the JVM's default", "the default SSLContext"), "the default SSLContext");
        if (g == null) {
            return javax.net.ssl.SSLContext.getDefault();
        }
        if (!g.defaults.containsKey("SSLContext")) {
            // The JDK's is one for the JVM, with the host's randomness, and keeps sessions from one run to the next.
            javax.net.ssl.SSLContext made = javax.net.ssl.SSLContext.getInstance("TLS");
            try {
                SeedsRt.sslContextInit(made, null, null, null);
            } catch (java.security.KeyManagementException e) {
                throw new java.security.NoSuchAlgorithmException("no default SSLContext", e); // As the JDK's says it.
            }
            g.defaults.put("SSLContext", made);
        }
        return (javax.net.ssl.SSLContext) g.defaults.get("SSLContext");
    }

    @InsteadOf(value = "javax.net.ssl.SSLContext.setDefault", in = InsteadOf.Code.ALL)
    public static void sslContext_setDefault(javax.net.ssl.SSLContext context) {
        java.util.Objects.requireNonNull(context);
        setDefault("SSLContext", context);
    }

    // ---- the map from file names to content types ----

    @InsteadOf(value = "java.net.URLConnection.getFileNameMap", in = InsteadOf.Code.ALL)
    public static java.net.FileNameMap urlConnection_getFileNameMap() {
        java.net.FileNameMap set = (java.net.FileNameMap) getDefault("FileNameMap", () -> null);
        return set != null ? set : java.net.URLConnection.getFileNameMap();
    }

    @InsteadOf(value = "java.net.URLConnection.setFileNameMap", in = InsteadOf.Code.ALL)
    public static void urlConnection_setFileNameMap(java.net.FileNameMap map) {
        setDefault("FileNameMap", map);
    }

    @InsteadOf(value = "java.net.URLConnection.guessContentTypeFromName", in = InsteadOf.Code.ALL)
    public static String urlConnection_guessContentTypeFromName(String name) {
        return urlConnection_getFileNameMap().getContentTypeFor(name);
    }

    // ---- the MBean servers MBeanServerFactory keeps ----

    private static final Op READ_SERVERS = Op.use("look for an MBean server", "the MBean servers");
    private static final Op SET_SERVERS = Op.change("keep an MBean server", "the MBean servers");

    @InsteadOf(value = "javax.management.MBeanServerFactory.createMBeanServer", in = InsteadOf.Code.ALL)
    public static javax.management.MBeanServer mBeanServerFactory_createMBeanServer() {
        return mBeanServerFactory_createMBeanServer(null);
    }

    /** {@code MBeanServerFactory.createMBeanServer}: kept for {@code findMBeanServer}, by the process, not the JVM. */
    @InsteadOf(value = "javax.management.MBeanServerFactory.createMBeanServer", in = InsteadOf.Code.ALL)
    public static javax.management.MBeanServer mBeanServerFactory_createMBeanServer(String domain) {
        JvmGlobals g = current();
        if (g == null) {
            return javax.management.MBeanServerFactory.createMBeanServer(domain);
        }
        SystemRt.shareInOrder(SET_SERVERS, "the MBean servers");
        javax.management.MBeanServer made = javax.management.MBeanServerFactory.newMBeanServer(domain);
        g.mbeanServers.add(made);
        return made;
    }

    @InsteadOf(value = "javax.management.MBeanServerFactory.findMBeanServer", in = InsteadOf.Code.ALL)
    public static java.util.ArrayList<javax.management.MBeanServer> mBeanServerFactory_findMBeanServer(String id) {
        JvmGlobals g = current();
        if (g == null) {
            return javax.management.MBeanServerFactory.findMBeanServer(id);
        }
        SystemRt.shareInOrder(READ_SERVERS, "the MBean servers");
        java.util.ArrayList<javax.management.MBeanServer> found = new java.util.ArrayList<>(g.mbeanServers);
        if (id != null) {
            found.removeIf(s -> !id.equals(serverId(s)));
        }
        return found;
    }

    private static Object serverId(javax.management.MBeanServer s) {
        try {
            return s.getAttribute(javax.management.MBeanServerDelegate.DELEGATE_NAME, "MBeanServerId");
        } catch (javax.management.JMException e) {
            return null;
        }
    }

    @InsteadOf(value = "javax.management.MBeanServerFactory.releaseMBeanServer", in = InsteadOf.Code.ALL)
    public static void mBeanServerFactory_releaseMBeanServer(javax.management.MBeanServer server) {
        JvmGlobals g = current();
        if (g == null) {
            javax.management.MBeanServerFactory.releaseMBeanServer(server);
            return;
        }
        SystemRt.shareInOrder(SET_SERVERS, "the MBean servers");
        if (!g.mbeanServers.removeIf(s -> s == server)) {
            throw new IllegalArgumentException("MBeanServer was not created by this factory");
        }
    }

    /** A run's program has no terminal, whatever the host was started from. */
    @InsteadOf(value = "java.lang.System.console", in = InsteadOf.Code.ALL)
    public static java.io.Console system_console() {
        return current() != null ? null : System.console();
    }

    /**
     * A run has no flight recorder, as a JVM may have none, whatever the host's says: a library that asks first (Netty 4.2)
     * then leaves it alone, and makes none of the calls that {@link JdkRefusals} ends a run for.
     */
    @InsteadOf(value = "jdk.jfr.FlightRecorder.isAvailable", in = InsteadOf.Code.ALL)
    public static boolean flightRecorder_isAvailable() {
        return current() == null && hostJfr("isAvailable");
    }

    @InsteadOf(value = "jdk.jfr.FlightRecorder.isInitialized", in = InsteadOf.Code.ALL)
    public static boolean flightRecorder_isInitialized() {
        return current() == null && hostJfr("isInitialized");
    }

    /** By name: a JVM may lack the module. */
    private static boolean hostJfr(String asks) {
        try {
            return (boolean)
                    Class.forName("jdk.jfr.FlightRecorder").getMethod(asks).invoke(null);
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /** False until the program sets it: see {@code HostBridge.imageIOUseCache}, which the JDK's own code asks. */
    @InsteadOf(value = "javax.imageio.ImageIO.getUseCache", in = InsteadOf.Code.ALL)
    public static boolean imageIO_getUseCache() {
        SystemRt.share(Op.use("read the JVM's default", "ImageIO's cache"));
        JvmGlobals g = current();
        return g != null ? g.imageCache : javax.imageio.ImageIO.getUseCache();
    }

    @InsteadOf(value = "javax.imageio.ImageIO.setUseCache", in = InsteadOf.Code.ALL)
    public static void imageIO_setUseCache(boolean use) {
        SystemRt.share(Op.change("set the JVM's default", "ImageIO's cache"));
        JvmGlobals g = current();
        if (g != null) {
            g.imageCache = use;
        }
    }

    @InsteadOf(value = "javax.imageio.ImageIO.getCacheDirectory", in = InsteadOf.Code.ALL)
    public static java.io.File imageIO_getCacheDirectory() {
        SystemRt.share(Op.use("read the JVM's default", "ImageIO's cache"));
        JvmGlobals g = current();
        return g != null ? g.imageCacheDirectory : javax.imageio.ImageIO.getCacheDirectory();
    }

    @InsteadOf(value = "javax.imageio.ImageIO.setCacheDirectory", in = InsteadOf.Code.ALL)
    public static void imageIO_setCacheDirectory(java.io.File directory) {
        if (directory != null && !FilesRt.file_isDirectory(directory)) {
            throw new IllegalArgumentException("Not a directory!"); // the JDK's words
        }
        SystemRt.share(Op.change("set the JVM's default", "ImageIO's cache"));
        JvmGlobals g = current();
        if (g != null) {
            g.imageCacheDirectory = directory;
        }
    }

    @InsteadOf(value = "java.net.HttpURLConnection.getFollowRedirects", in = InsteadOf.Code.ALL)
    public static boolean httpURLConnection_getFollowRedirects() {
        SystemRt.share(Op.use("read the JVM's default", "the default followRedirects"));
        JvmGlobals g = current();
        return g != null && g.followRedirects != null
                ? g.followRedirects
                : java.net.HttpURLConnection.getFollowRedirects();
    }

    @InsteadOf(value = "java.net.HttpURLConnection.setFollowRedirects", in = InsteadOf.Code.ALL)
    public static void httpURLConnection_setFollowRedirects(boolean follow) {
        SystemRt.share(Op.change("set the JVM's default", "the default followRedirects"));
        JvmGlobals g = current();
        if (g != null) {
            g.followRedirects = follow;
        }
    }

    /** {@code URLConnection.getDefaultUseCaches()}, an instance method on the JVM's default. */
    @InsteadOf(
            value = {
                "java.net.URLConnection#getDefaultUseCaches",
                "java.net.HttpURLConnection#getDefaultUseCaches",
                "java.net.JarURLConnection#getDefaultUseCaches",
                "javax.net.ssl.HttpsURLConnection#getDefaultUseCaches"
            },
            in = InsteadOf.Code.ALL)
    public static boolean urlConnection_getDefaultUseCaches(java.net.URLConnection c) {
        SystemRt.shareInOrder(Op.use("read the JVM's default", "the default useCaches"), "the default useCaches");
        JvmGlobals g = current();
        return g != null && g.defaultUseCaches != null ? g.defaultUseCaches : c.getDefaultUseCaches();
    }

    @InsteadOf(
            value = {
                "java.net.URLConnection#setDefaultUseCaches",
                "java.net.HttpURLConnection#setDefaultUseCaches",
                "java.net.JarURLConnection#setDefaultUseCaches",
                "javax.net.ssl.HttpsURLConnection#setDefaultUseCaches"
            },
            in = InsteadOf.Code.ALL)
    public static void urlConnection_setDefaultUseCaches(java.net.URLConnection c, boolean use) {
        SystemRt.shareInOrder(Op.change("set the JVM's default", "the default useCaches"), "the default useCaches");
        JvmGlobals g = current();
        if (g != null) {
            g.defaultUseCaches = use;
        }
    }

    @InsteadOf(value = "java.net.URLConnection.getDefaultUseCaches", in = InsteadOf.Code.ALL)
    public static boolean urlConnection_getDefaultUseCaches(String protocol) {
        SystemRt.shareInOrder(Op.use("read the JVM's default", "the default useCaches"), "the default useCaches");
        JvmGlobals g = current();
        Boolean b = g == null ? null : g.defaultUseCachesBy.get(protocol.toLowerCase(Locale.ROOT));
        return b != null ? b : java.net.URLConnection.getDefaultUseCaches(protocol);
    }

    @InsteadOf(value = "java.net.URLConnection.setDefaultUseCaches", in = InsteadOf.Code.ALL)
    public static void urlConnection_setDefaultUseCaches(String protocol, boolean use) {
        SystemRt.shareInOrder(Op.change("set the JVM's default", "the default useCaches"), "the default useCaches");
        JvmGlobals g = current();
        if (g != null) {
            g.defaultUseCachesBy.put(protocol.toLowerCase(Locale.ROOT), use);
        }
    }

    // ---- security properties, the JAAS login configuration, the policy ----

    /**
     * {@code javax.security.auth.login.Configuration.getConfiguration()}: the process's. Until it sets one, it is of the file
     * that its property names, on its own disk; with none named, there are no logins, as on a machine without the file that
     * the JDK then looks for in the user's home directory (which would be the host's user's).
     */
    @InsteadOf(value = "javax.security.auth.login.Configuration.getConfiguration", in = InsteadOf.Code.ALL)
    public static javax.security.auth.login.Configuration loginConfiguration_get() {
        JvmGlobals g = current();
        if (g != null && g.defaults.get("LoginConfiguration") == null) { // Set to null, it is looked for again.
            String named = g.process.propertiesNow().getProperty("java.security.auth.login.config");
            g.defaults.put("LoginConfiguration", named == null ? new NoLogins() : loginsOf(named));
        }
        return (javax.security.auth.login.Configuration)
                getDefault("LoginConfiguration", javax.security.auth.login.Configuration::getConfiguration);
    }

    private static final class NoLogins extends javax.security.auth.login.Configuration {
        @Override
        public javax.security.auth.login.AppConfigurationEntry[] getAppConfigurationEntry(String name) {
            return null;
        }
    }

    /** {@code named} as the JDK takes the property: a URL or a file, with another = before it for this file alone. */
    private static javax.security.auth.login.Configuration loginsOf(String named) {
        String name = named.startsWith("=") ? named.substring(1) : named;
        java.net.URI uri;
        try {
            uri = new java.net.URL(name).toURI();
        } catch (java.net.MalformedURLException | java.net.URISyntaxException e) {
            java.io.File file = new java.io.File(name);
            if (!FilesRt.file_exists(file)) { // Else the JDK looks once more, on the host's disk.
                throw new SecurityException(new java.io.IOException(name + " (No such file or directory)"));
            }
            uri = FilesRt.file_toURI(file);
        }
        try {
            return javax.security.auth.login.Configuration.getInstance(
                    "JavaLoginConfig", new java.security.URIParameter(uri));
        } catch (java.security.NoSuchAlgorithmException e) {
            Throwable cause = e;
            while (cause.getCause() != null && !(cause instanceof java.io.IOException)) {
                cause = cause.getCause();
            }
            throw new SecurityException(cause);
        }
    }

    @InsteadOf(value = "javax.security.auth.login.Configuration.setConfiguration", in = InsteadOf.Code.ALL)
    public static void loginConfiguration_set(javax.security.auth.login.Configuration c) {
        setDefault("LoginConfiguration", c);
    }

    @SuppressWarnings("removal")
    @InsteadOf(value = "java.security.Policy.getPolicy", in = InsteadOf.Code.ALL)
    public static java.security.Policy policy_get() {
        return (java.security.Policy) getDefault("Policy", java.security.Policy::getPolicy);
    }

    @SuppressWarnings("removal")
    @InsteadOf(value = "java.security.Policy.setPolicy", in = InsteadOf.Code.ALL)
    public static void policy_set(java.security.Policy p) {
        setDefault("Policy", p);
    }

    /** {@code Security.getProperty}: the process's, else the JDK's (which the JDK's own code reads, not these). */
    @InsteadOf(value = "java.security.Security.getProperty", in = InsteadOf.Code.ALL)
    public static String security_getProperty(String key) {
        SystemRt.shareInOrder(Op.use("read a security property", "security property " + key), "the security properties");
        JvmGlobals g = current();
        if (g != null && g.security.containsKey(key)) {
            return g.security.get(key);
        }
        return java.security.Security.getProperty(key);
    }

    @InsteadOf(value = "java.security.Security.setProperty", in = InsteadOf.Code.ALL)
    public static void security_setProperty(String key, String value) {
        java.util.Objects.requireNonNull(key);
        java.util.Objects.requireNonNull(value);
        SystemRt.shareInOrder(Op.change("set a security property", "security property " + key), "the security properties");
        JvmGlobals g = current();
        if (g != null) {
            g.security.put(key, value);
        }
    }

    // ---- the standard streams ----

    /**
     * The run's output, one object for every thread, as a process has one: written through the stream of the thread
     * that writes ({@link ProcessRt#out}), with no lock of its own. That stream is a real one, whose lock its thread
     * holds through the step that a line is, so the program must never have it: a thread writing to another's would
     * wait on that lock for real, where the schedule can't see it.
     */
    private static final java.io.PrintStream WRITERS = new WritersStream();

    private static final class WritersStream extends java.io.PrintStream {
        WritersStream() {
            super(java.io.OutputStream.nullOutputStream(), true, java.nio.charset.StandardCharsets.UTF_8);
        }

        private static java.io.PrintStream writer() {
            return ProcessRt.out();
        }

        @Override
        public void write(int b) {
            writer().write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            writer().write(b, off, len);
        }

        @Override
        public void write(byte[] b) throws java.io.IOException {
            writer().write(b);
        }

        @Override
        public void writeBytes(byte[] b) {
            writer().writeBytes(b);
        }

        @Override
        public void flush() {
            writer().flush();
        }

        @Override
        public void close() {}

        @Override
        public boolean checkError() {
            return writer().checkError();
        }

        @Override
        public void print(boolean x) {
            writer().print(x);
        }

        @Override
        public void print(char x) {
            writer().print(x);
        }

        @Override
        public void print(int x) {
            writer().print(x);
        }

        @Override
        public void print(long x) {
            writer().print(x);
        }

        @Override
        public void print(float x) {
            writer().print(x);
        }

        @Override
        public void print(double x) {
            writer().print(x);
        }

        @Override
        public void print(char[] x) {
            writer().print(x);
        }

        @Override
        public void print(String x) {
            writer().print(x);
        }

        @Override
        public void print(Object x) {
            writer().print(x);
        }

        @Override
        public void println() {
            writer().println();
        }

        @Override
        public void println(boolean x) {
            writer().println(x);
        }

        @Override
        public void println(char x) {
            writer().println(x);
        }

        @Override
        public void println(int x) {
            writer().println(x);
        }

        @Override
        public void println(long x) {
            writer().println(x);
        }

        @Override
        public void println(float x) {
            writer().println(x);
        }

        @Override
        public void println(double x) {
            writer().println(x);
        }

        @Override
        public void println(char[] x) {
            writer().println(x);
        }

        @Override
        public void println(String x) {
            writer().println(x);
        }

        @Override
        public void println(Object x) {
            writer().println(x);
        }

        @Override
        public java.io.PrintStream printf(String f, Object... a) {
            writer().printf(f, a);
            return this;
        }

        @Override
        public java.io.PrintStream printf(Locale l, String f, Object... a) {
            writer().printf(l, f, a);
            return this;
        }

        @Override
        public java.io.PrintStream format(String f, Object... a) {
            writer().format(f, a);
            return this;
        }

        @Override
        public java.io.PrintStream format(Locale l, String f, Object... a) {
            writer().format(l, f, a);
            return this;
        }

        @Override
        public java.io.PrintStream append(CharSequence c) {
            writer().append(c);
            return this;
        }

        @Override
        public java.io.PrintStream append(CharSequence c, int start, int end) {
            writer().append(c, start, end);
            return this;
        }

        @Override
        public java.io.PrintStream append(char c) {
            writer().append(c);
            return this;
        }
    }

    /** {@code System.out}: what the process set, else the run's output. */
    public static java.io.PrintStream out() {
        SystemRt.reads(READ_STREAM);
        JvmGlobals g = current();
        return g != null && g.out != null ? g.out : WRITERS;
    }

    /** {@code System.err}: what the process set, else the run's output. */
    public static java.io.PrintStream err() {
        SystemRt.reads(READ_STREAM);
        JvmGlobals g = current();
        return g != null && g.err != null ? g.err : WRITERS;
    }

    /** What the process set as {@code System.err}, or null if it set none (it is the run's output). */
    static java.io.PrintStream programsErr() {
        JvmGlobals g = current();
        return g == null ? null : g.err;
    }

    /** {@code System.in}: what the process set, else empty, never the host's. */
    public static java.io.InputStream in() {
        SystemRt.share(READ_STREAM); // A step: unlike out and err, asked for seldom, and what is read of it takes none.
        JvmGlobals g = current();
        if (g == null) {
            return java.io.InputStream.nullInputStream();
        }
        if (g.in == null) {
            g.in = java.io.InputStream.nullInputStream();
        }
        return g.in;
    }

    @InsteadOf(value = "java.lang.System.setOut", in = InsteadOf.Code.ALL)
    public static void system_setOut(java.io.PrintStream out) {
        CrossingsRt.all(); // Native code sets it, after the stores before the call.
        SystemRt.share(SET_STREAM);
        JvmGlobals g = current();
        if (g != null) {
            g.out = out; // null: the run's own again
        }
    }

    @InsteadOf(value = "java.lang.System.setErr", in = InsteadOf.Code.ALL)
    public static void system_setErr(java.io.PrintStream err) {
        CrossingsRt.all(); // Native code sets it, after the stores before the call.
        SystemRt.share(SET_STREAM);
        JvmGlobals g = current();
        if (g != null) {
            g.err = err; // null: the run's own again
        }
    }

    @InsteadOf(value = "java.lang.System.setIn", in = InsteadOf.Code.ALL)
    public static void system_setIn(java.io.InputStream in) {
        CrossingsRt.all(); // Native code sets it, after the stores before the call.
        SystemRt.share(SET_STREAM);
        JvmGlobals g = current();
        if (g != null) {
            g.in = in; // null: the run's own again
        }
    }
}
