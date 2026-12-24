package nz.rd.determino.internal.sandbox;

import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * The guest's system properties and environment: its node's own ({@code Machine.baseProperties} and what the
 * scenario set), never the host's. The JDK keeps the properties in a {@code ConcurrentHashMap}: asking for one or setting one
 * is a step, but in a static initialiser, which doesn't switch, and what a thread did before it set one is seen by a thread
 * that then reads them.
 */
public final class SystemRt {
    private SystemRt() {}

    private static Nodes.Node node() {
        Ctx c = Engine.current();
        if (c == null) {
            return null;
        }
        Machine m = Machine.of(c);
        return m == null ? null : m.world.nodes.node(c);
    }

    /** The node's properties; for code no run controls, a fixed set like a node's. */
    private static Properties properties() {
        Nodes.Node n = node();
        return n != null ? n.properties() : OUTSIDE;
    }

    /** As {@link #properties}, only to read one. */
    private static Properties propertiesNow() {
        Nodes.Node n = node();
        return n != null ? n.propertiesNow() : OUTSIDE;
    }

    private static final Properties OUTSIDE = Nodes.baseProperties(null);

    /** A step that reads or changes what the process's threads share, on a run's thread. */
    static void share(Op op) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        if (m != null) {
            m.share(c, op);
        }
    }

    /**
     * A run's thread reads something the process's threads share, with no step: the search is told, or it would take the
     * thread for one that touched nothing since its last step, and never try what another does to it first.
     */
    static void reads(Op op) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        if (m != null) {
            m.engine().unseen(op);
        }
    }

    /** What the threads that read and set the properties synchronise through: the map they are in. */
    private static final Object MAP = "the system properties' map";

    /** {@link #share}, for the properties. */
    private static void shareMap(Op op) {
        share(op);
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        if (m != null) {
            m.acquire(c, MAP);
            if (op.changesAnything()) {
                m.release(c, MAP);
            }
        }
    }

    private static Op readOf(String key) {
        return Op.use("read a system property", "system property " + key);
    }

    @InsteadOf("java.lang.System.getProperty")
    public static String getProperty(String key) {
        checkKey(key);
        shareMap(readOf(key));
        return propertiesNow().getProperty(key, null);
    }

    @InsteadOf("java.lang.System.getProperty")
    public static String getProperty(String key, String def) {
        checkKey(key);
        shareMap(readOf(key));
        return propertiesNow().getProperty(key, def);
    }

    /** What the JDK's {@code conf/net.properties} says, as it comes: the host's may have been changed. */
    private static final java.util.Map<String, String> NET_PROPERTIES = java.util.Map.of(
            "java.net.useSystemProxies", "false",
            "http.nonProxyHosts", "localhost|127.*|[::1]",
            "ftp.nonProxyHosts", "localhost|127.*|[::1]",
            "jdk.http.auth.tunneling.disabledSchemes", "Basic",
            "jdk.http.ntlm.transparentAuth", "disabled",
            "jdk.net.unixdomain.tmpdir", "/tmp");

    /** The JDK's network settings, for its clients inside: the process's properties, then {@link #NET_PROPERTIES}. */
    @InsteadOf(value = "sun.net.NetProperties.get", in = InsteadOf.Code.ALL)
    public static String netProperties_get(String key) {
        return getProperty(key, NET_PROPERTIES.get(key));
    }

    @InsteadOf(value = "sun.net.NetProperties.getInteger", in = InsteadOf.Code.ALL)
    public static Integer netProperties_getInteger(String key, int def) {
        String value = netProperties_get(key);
        try {
            return value == null ? def : Integer.decode(value);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @InsteadOf(value = "sun.net.NetProperties.getBoolean", in = InsteadOf.Code.ALL)
    public static Boolean netProperties_getBoolean(String key) {
        String value = netProperties_get(key);
        return value == null ? null : Boolean.valueOf(value);
    }

    /** A property as the sandbox's own code reads it: no step, but the search is told. */
    static String propertyNow(String key, String def) {
        reads(readOf(key));
        return propertiesNow().getProperty(key, def);
    }

    @InsteadOf("java.lang.System.setProperty")
    public static String setProperty(String key, String value) {
        checkKey(key);
        if (value == null) {
            throw new NullPointerException("value can't be null");
        }
        shareMap(Op.change("set a system property", "system property " + key));
        return (String) properties().setProperty(key, value);
    }

    @InsteadOf("java.lang.System.clearProperty")
    public static String clearProperty(String key) {
        checkKey(key);
        shareMap(Op.change("clear a system property", "system property " + key));
        return (String) properties().remove(key);
    }

    /** Live: what the guest does to it, it sees. */
    @InsteadOf("java.lang.System.getProperties")
    public static Properties getProperties() {
        return properties();
    }

    /** This object from now on, with any defaults of its own, or (for null) the ones the node started with. */
    @InsteadOf("java.lang.System.setProperties")
    public static void setProperties(Properties props) {
        shareMap(Op.change("set the system properties", Op.ANYTHING));
        Nodes.Node n = node();
        if (n != null) {
            n.setProperties(props);
        }
    }

    @InsteadOf("java.lang.System.getenv")
    public static Map<String, String> getenv() {
        Nodes.Node n = node();
        return Collections.unmodifiableMap(n == null ? Map.of() : n.env);
    }

    @InsteadOf("java.lang.System.getenv")
    public static String getenv(String name) {
        if (name == null) {
            throw new NullPointerException();
        }
        Nodes.Node n = node();
        return n == null ? null : n.env.get(name);
    }

    /**
     * {@code Runtime.availableProcessors()}, in the program and the JDK's code inside: the run's
     * ({@code Scenario.processors}); for code no run controls, the default.
     */
    @InsteadOf(value = "java.lang.Runtime#availableProcessors", in = InsteadOf.Code.ALL)
    public static int availableProcessors(Runtime runtime) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        return m == null ? MachineConfig.PROCESSORS : m.config.jvm().processors();
    }

    /**
     * {@code String.intern()}: what the JVM's own table has, which its literals are in too, and else a copy goes in, never the
     * string itself. Which strings are there already is the host's: put in by an earlier run, or the build. So a string that
     * is no literal, and didn't come from here, is never its own {@code intern()}; on a JVM, the first such is.
     */
    @InsteadOf(value = "java.lang.String#intern", in = InsteadOf.Code.ALL)
    public static String intern(String s) {
        return new String(s).intern();
    }

    /** The platform the current run pretends to be, or null (outside a run, or none given: Linux on amd64). */
    static nz.rd.determino.Platform platform() {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        return m == null ? null : m.config.jvm().platform();
    }

    /**
     * {@code ByteOrder.nativeOrder()}, in the program and the JDK's code inside, and the byte order the run lays out
     * wide accesses to bytes in ({@code Unsafe} and {@code VarHandle} on {@code byte[]}, off-heap memory): the
     * platform's ({@code Sandbox.platform}), else the host's.
     */
    @InsteadOf(value = "java.nio.ByteOrder.nativeOrder", in = InsteadOf.Code.ALL)
    public static java.nio.ByteOrder nativeOrder() {
        nz.rd.determino.Platform p = platform();
        return p == null ? java.nio.ByteOrder.nativeOrder() : p.byteOrder();
    }

    /** Whether the run's byte order differs from the host's: off-heap memory, which is the host's, is then swapped. */
    static boolean swapsOffHeap() {
        return nativeOrder() != java.nio.ByteOrder.nativeOrder();
    }

    /** {@code jdk.internal.misc.Unsafe.isBigEndian()} in the JDK's code inside: the run's. */
    @InsteadOf(value = "jdk.internal.misc.Unsafe#isBigEndian", in = InsteadOf.Code.ALL)
    public static boolean isBigEndian(Object unsafe) {
        return nativeOrder() == java.nio.ByteOrder.BIG_ENDIAN;
    }

    /** {@code jdk.internal.misc.Unsafe.unalignedAccess()} in the JDK's code inside: the platform's, else true (x86). */
    @InsteadOf(value = "jdk.internal.misc.Unsafe#unalignedAccess", in = InsteadOf.Code.ALL)
    public static boolean unalignedAccess(Object unsafe) {
        nz.rd.determino.Platform p = platform();
        return p == null || p.unalignedAccess();
    }

    /** What {@link #platformStatic} answers for a field that isn't one of the platform's. */
    static final Object NOT_PLATFORM = new Object();

    /**
     * The value of a static field of the host's JDK that says something about the platform, as the run's platform
     * has it, or {@link #NOT_PLATFORM}. Read by libraries outside the JDK's API: Netty reads
     * {@code java.nio.Bits.UNALIGNED} through {@code sun.misc.Unsafe} ({@code PlatformDependent0}), which reaches the
     * host's class, so the platform's answer goes there.
     */
    static Object platformStatic(java.lang.reflect.Field f) {
        if (f.getDeclaringClass().getName().equals("java.nio.Bits")
                && f.getName().equalsIgnoreCase("unaligned")
                && f.getType() == boolean.class) {
            return unalignedAccess(null); // UNALIGNED from JDK 11, unaligned in 9 and 10.
        }
        return NOT_PLATFORM;
    }

    /**
     * {@code System.lineSeparator()}: the node's {@code line.separator} as it started (a JVM reads it once, at
     * startup; setting the property later changes nothing), {@code "\n"} unless the scenario sets it.
     */
    @InsteadOf("java.lang.System.lineSeparator")
    public static String lineSeparator() {
        Nodes.Node n = node();
        return n == null ? "\n" : n.initialProperties.getProperty("line.separator", "\n");
    }

    /** The same for the JDK's own code (HostAgent's bridge): null off a run's threads. */
    public static String runLineSeparator() {
        return node() == null ? null : lineSeparator();
    }

    private static void checkKey(String key) {
        if (key == null) {
            throw new NullPointerException("key can't be null");
        }
        if (key.isEmpty()) {
            throw new IllegalArgumentException("key can't be empty");
        }
    }

    // The boxes' property readers, which read the host's unless redirected here.

    @InsteadOf("java.lang.Integer.getInteger")
    public static Integer getInteger(String key) {
        return getInteger(key, (Integer) null);
    }

    @InsteadOf("java.lang.Integer.getInteger")
    public static Integer getInteger(String key, int def) {
        return getInteger(key, Integer.valueOf(def));
    }

    @InsteadOf("java.lang.Integer.getInteger")
    public static Integer getInteger(String key, Integer def) {
        String v = key == null || key.isEmpty() ? null : getProperty(key);
        try {
            return v == null ? def : Integer.decode(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @InsteadOf("java.lang.Long.getLong")
    public static Long getLong(String key) {
        return getLong(key, (Long) null);
    }

    @InsteadOf("java.lang.Long.getLong")
    public static Long getLong(String key, long def) {
        return getLong(key, Long.valueOf(def));
    }

    @InsteadOf("java.lang.Long.getLong")
    public static Long getLong(String key, Long def) {
        String v = key == null || key.isEmpty() ? null : getProperty(key);
        try {
            return v == null ? def : Long.decode(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @InsteadOf("java.lang.Boolean.getBoolean")
    public static boolean getBoolean(String key) {
        return key != null && !key.isEmpty() && Boolean.parseBoolean(getProperty(key));
    }

    // ---- java.time: the system clocks are the run's virtual clock ----

    /** The run's clock: each read is a read of the virtual time, a step, as {@code System.currentTimeMillis} is. */
    private static final class VirtualClock extends java.time.Clock {
        private final java.time.ZoneId zone;

        VirtualClock(java.time.ZoneId zone) {
            this.zone = zone;
        }

        @Override
        public java.time.ZoneId getZone() {
            return zone;
        }

        @Override
        public java.time.Clock withZone(java.time.ZoneId z) {
            return new VirtualClock(z);
        }

        @Override
        public java.time.Instant instant() {
            return java.time.Instant.ofEpochMilli(TimeRt.currentTimeMillis());
        }

        @Override
        public long millis() {
            return TimeRt.currentTimeMillis();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof VirtualClock v && v.zone.equals(zone);
        }

        @Override
        public int hashCode() {
            return zone.hashCode() + 1;
        }

        @Override
        public String toString() {
            return "VirtualClock[" + zone + "]";
        }
    }

    private static final java.time.Clock UTC = new VirtualClock(java.time.ZoneOffset.UTC);

    /** {@code Clock.systemUTC()}: the run's clock, in UTC. */
    @InsteadOf("java.time.Clock.systemUTC")
    public static java.time.Clock utcClock() {
        return UTC;
    }

    /** {@code Clock.systemDefaultZone()} and {@code X.now()}: the run's clock, in the run's default zone. */
    @InsteadOf("java.time.Clock.systemDefaultZone")
    public static java.time.Clock clock() {
        return new VirtualClock(JvmGlobals.zoneId_systemDefault());
    }

    /** {@code X.now(zone)}: the run's clock in that zone. */
    public static java.time.Clock clockIn(java.time.ZoneId zone) {
        return UTC.withZone(java.util.Objects.requireNonNull(zone));
    }

    /** {@code ManagementFactory.getPlatformMBeanServer()}: the node's own, not the host JVM's (which every run would share). */
    @InsteadOf("java.lang.management.ManagementFactory.getPlatformMBeanServer")
    public static javax.management.MBeanServer getPlatformMBeanServer() {
        Nodes.Node n = node();
        if (n == null) {
            return java.lang.management.ManagementFactory.getPlatformMBeanServer();
        }
        Nodes.Node process = n.process != null ? n.process : n;
        if (process.mbeans == null) {
            process.mbeans = JvmGlobals.mBeanServerFactory_createMBeanServer(); // As the JDK's: found by the factory.
        }
        return process.mbeans;
    }
}
