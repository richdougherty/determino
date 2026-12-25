package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import nz.rd.determino.NetworkInterfaces;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;
import nz.rd.determino.internal.jdk.JdkClasses;

/**
 * What the guest's stand-in sockets ({@code determino.replace.java.net}) call: {@link Net}, for the run their
 * thread is in. Handles are ints, a run's own. Addresses are made without a resolver: a name keeps its name, and
 * gets an address in 10/8 from it, the same in every run.
 */
public final class SocketsRt {
    private SocketsRt() {}

    private static Ctx ctx() {
        Ctx c = Engine.current();
        if (c == null) {
            throw new IllegalStateException(
                    "a socket used on thread \"" + Thread.currentThread().getName() + "\", which no run controls");
        }
        return c;
    }

    private static Net net(Ctx c) {
        return Machine.of(c).world.net;
    }

    /** {@code jdk.net.Sockets.supportedOptions}, asked about the run's sockets: what each of them says of itself. */
    @InsteadOf("jdk.net.Sockets.supportedOptions")
    public static java.util.Set<java.net.SocketOption<?>> supportedOptions(Class<?> socket) {
        if (Program.isCopy(socket)) {
            String name = socket.getName().replaceFirst(".*(?=java\\.net\\.)", ""); // The JDK class's, however it goes.
            switch (name) {
                case "java.net.Socket":
                    return ChannelOptions.CLASSIC_SOCKET;
                case "java.net.ServerSocket":
                    return ChannelOptions.CLASSIC_SERVER;
                case "java.net.DatagramSocket":
                    return ChannelOptions.CLASSIC_DATAGRAM;
                default:
            }
        }
        return jdk.net.Sockets.supportedOptions(socket); // Its own answer, or its refusal.
    }

    /** A channel's operation, for {@link #interruptibly}. */
    public interface Io<T> {
        T run() throws IOException;
    }

    /** A connect of a connected socket, in the words of the JDK that runs this: JDK 25's begin with a capital. */
    public static java.net.SocketException alreadyConnected() {
        return new java.net.SocketException(
                Runtime.version().feature() >= 25 ? "Already connected" : "already connected");
    }

    /**
     * An {@code InterruptibleChannel}'s operation, as the JDK's {@code begin}/{@code end} make it: with the thread's
     * interrupt status set on the way in, or set while it waits (which wakes it), {@code channel} is closed and it
     * throws {@code ClosedByInterruptException}, the status still set. Closed by another thread while it waits, it
     * throws {@code AsynchronousCloseException}. A classic socket's streams don't come here:
     * they keep waiting.
     */
    public static <T> T interruptibly(java.io.Closeable channel, Io<T> op) throws IOException {
        Ctx c = ctx();
        Machine m = Machine.of(c);
        if (m.parking.interruptSeen(c)) {
            channel.close();
            throw new java.nio.channels.ClosedByInterruptException();
        }
        m.world.net.interruptible(c, true);
        try {
            return op.run();
        } catch (java.nio.channels.ClosedByInterruptException e) {
            m.world.net.interruptible(c, false);
            channel.close();
            throw e;
        } catch (java.net.SocketException e) {
            boolean open = channel instanceof Opened o
                    ? o.$determino$isOpen()
                    : !(channel instanceof java.nio.channels.Channel ch) || ch.isOpen();
            if (!open) {
                throw new java.nio.channels.AsynchronousCloseException();
            }
            throw e;
        } finally {
            m.world.net.interruptible(c, false);
        }
    }

    public static int listen(Object socket, String host, int port) throws IOException {
        Ctx c = ctx();
        return net(c).listen(c, name(c, socket), host, port);
    }

    public static int listenerPort(int id) {
        return net(ctx()).listenerPort(id);
    }

    public static String listenerHost(int id) {
        return net(ctx()).listenerHost(id);
    }

    public static int accept(int id, int timeoutMillis) throws IOException {
        Ctx c = ctx();
        return net(c).accept(c, id, timeoutMillis);
    }

    public static void closeListener(Object socket, int id) {
        Ctx c = ctx();
        net(c).closeListener(c, name(c, socket), id);
    }

    public static int connect(Object socket, String host, int port, int timeoutMillis) throws IOException {
        Ctx c = ctx();
        return net(c).connect(c, name(c, socket), host, port, timeoutMillis);
    }

    public static int read(int id, byte[] b, int off, int len, int timeoutMillis) throws IOException {
        Ctx c = ctx();
        return net(c).read(c, id, b, off, len, timeoutMillis);
    }

    public static int available(int id) throws IOException {
        Ctx c = ctx();
        return net(c).available(c, id);
    }

    public static void write(int id, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        net(c).write(c, id, b, off, len);
    }

    /**
     * Before {@code socket} (or a channel, or an end of a pipe) says something of itself, such as whether it is open: a step on
     * that object alone. What changes the answer is a step on it too: the call's own, given the object, or {@link #sets}.
     */
    public static void asks(Object socket) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            Machine.of(c).step(c, Op.use("ask", name(c, socket)));
        }
    }

    /** A socket's object, for a step that changes what it says of itself. */
    private static String name(Ctx c, Object socket) {
        return Machine.of(c).names.name(c, socket);
    }

    /** Before a call that changes what {@code socket} says of itself, and has no step of its own. */
    public static void sets(Object socket) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            Machine.of(c).step(c, Op.change("set up", name(c, socket)));
        }
    }

    /** As a call changes what {@code socket} says of itself with no step at all: a search is told. */
    public static void told(Object socket) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            c.engine().unseen(Op.change("set up", name(c, socket)));
        }
    }

    /** A channel's own look at whether it is open, for the sandbox: not a step, as the program's question is. */
    public interface Opened {
        boolean $determino$isOpen();
    }

    /** What a call does that finds its socket or channel closed, or shut down: see {@link Net#found}. True. */
    public static boolean found() {
        Ctx c = ctx();
        return net(c).found(c);
    }

    /** False if it was closed or shut down already. */
    public static boolean shutdownInput(Object socket, int id) {
        Ctx c = ctx();
        return net(c).shutdownInput(c, name(c, socket), id);
    }

    /** False if it was closed or shut down already. */
    public static boolean shutdownOutput(Object socket, int id) {
        Ctx c = ctx();
        return net(c).shutdownOutput(c, name(c, socket), id);
    }

    /** A step before a look at whether a socket is open and at an option of its, or before one is set. */
    public static void option(Object socket, int id, boolean sets) {
        if (id >= 0) {
            Ctx c = ctx();
            net(c).option(c, name(c, socket), id, sets);
        }
    }

    public static void listenerOption(Object socket, int id, boolean sets) {
        if (id >= 0) {
            Ctx c = ctx();
            net(c).listenerOption(c, name(c, socket), id, sets);
        }
    }

    public static void udpOption(Object socket, int id, boolean sets) {
        if (id >= 0) {
            Ctx c = ctx();
            net(c).udpOption(c, name(c, socket), id, sets);
        }
    }

    /** {@link Net#close}. */
    public static void close(Object socket, int id, int linger, boolean shuts) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            net(c).close(c, name(c, socket), id, linger, shuts);
        }
    }

    public static int readNow(int id, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        return net(c).readNow(c, id, b, off, len);
    }

    public static int writeNow(int id, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        return net(c).writeNow(c, id, b, off, len);
    }

    public static int acceptNow(int id) throws IOException {
        Ctx c = ctx();
        return net(c).acceptNow(c, id);
    }

    /** Not steps: what a selector's guard asks. */
    public static boolean readable(int id) {
        return net(ctx()).readable(id);
    }

    public static boolean writable(int id) {
        return net(ctx()).writable(id);
    }

    public static boolean acceptable(int id) {
        return net(ctx()).acceptable(id);
    }

    public static void select(
            Runnable begin, java.util.function.BooleanSupplier ready, long timeoutMillis, String selector) {
        Ctx c = ctx();
        net(c).select(c, begin, ready, timeoutMillis, selector);
    }

    /**
     * An asynchronous channel's poller ({@code determino.replace.java.nio.channels.Asynchronous*}): waits, as a
     * selector does, until connection or listener {@code id} is ready for {@code op} ({@code SelectionKey.OP_READ},
     * {@code OP_WRITE} or {@code OP_ACCEPT}), or {@code timeoutMillis} pass (0: for ever). Whether it is ready; it may
     * return unready early, as a select may.
     */
    public static boolean awaitReady(int id, int op, long timeoutMillis, String what) {
        Ctx c = ctx();
        Net n = net(c);
        java.util.function.BooleanSupplier ready = op == java.nio.channels.SelectionKey.OP_READ
                ? () -> n.readable(id)
                : op == java.nio.channels.SelectionKey.OP_WRITE ? () -> n.writable(id) : () -> n.acceptable(id);
        n.select(c, null, ready, timeoutMillis, what);
        return ready.getAsBoolean();
    }

    // ---- pipes ----

    private static Pipes pipes(Ctx c) {
        return Machine.of(c).world.pipes;
    }

    public static int pipeOpen() {
        Ctx c = ctx();
        return pipes(c).open(c);
    }

    public static int pipeRead(int id, byte[] b, boolean waits) throws IOException {
        Ctx c = ctx();
        return pipes(c).read(c, id, b, waits);
    }

    public static int pipeWrite(int id, byte[] b, boolean waits) throws IOException {
        Ctx c = ctx();
        return pipes(c).write(c, id, b, waits);
    }

    public static void pipeClose(Object socket, int id, boolean source) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            pipes(c).close(c, name(c, socket), id, source);
        }
    }

    public static void pipeOption(Object socket, int id, boolean sets) {
        Ctx c = ctx();
        pipes(c).option(c, name(c, socket), id, sets);
    }

    /** Not steps, as {@link #readable}. */
    public static boolean pipeReadable(int id) {
        return pipes(ctx()).readable(id);
    }

    public static boolean pipeWritable(int id) {
        return pipes(ctx()).writable(id);
    }

    public static void touch(String what) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            net(c).touch(c, what);
        }
    }

    /** The calling thread, for a selector to know the one that selects. */
    public static String thread() {
        return ctx().id();
    }

    /** A selector's name for the run's trace: the n-th the calling node made. */
    public static String selectorName() {
        Ctx c = ctx();
        return "selector " + Machine.of(c).world.nextSelector++;
    }

    // ---- UDP ----

    public static int udpBind(Object socket, int port) throws IOException {
        Ctx c = ctx();
        return net(c).udpBind(c, name(c, socket), port);
    }

    /** Connects it to {@code host:port}; with a null host, disconnects it. */
    public static void udpConnect(Object socket, int id, String host, int port) throws IOException {
        Ctx c = ctx();
        net(c).udpConnect(c, name(c, socket), id, host, port);
    }

    private static final long PACKET_ROOM = packetRoom();

    private static long packetRoom() {
        try {
            return nz.rd.determino.internal.host.HostUnsafe.available()
                    ? nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(
                            java.net.DatagramPacket.class.getDeclaredField("bufLength"))
                    : -1;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    /**
     * Puts what was received in the program's packet: as much of it as the length the program gave the packet (which
     * receiving into it leaves as it was, though {@code getLength} then says what came).
     */
    public static void received(java.net.DatagramPacket p, byte[] data, String[] from) {
        int room = PACKET_ROOM < 0
                ? p.getData().length - p.getOffset()
                : nz.rd.determino.internal.host.HostUnsafe.getAndAddInt(p, PACKET_ROOM, 0);
        int n = Math.min(data.length, room);
        System.arraycopy(data, 0, p.getData(), p.getOffset(), n);
        p.setLength(n);
        if (PACKET_ROOM >= 0) {
            nz.rd.determino.internal.host.HostUnsafe.getAndAddInt(p, PACKET_ROOM, room - n);
        }
        int colon = from[0].lastIndexOf(':');
        p.setAddress(known(from[0].substring(0, colon)));
        p.setPort(Integer.parseInt(from[0].substring(colon + 1)));
    }

    public static int udpPort(int id) {
        return net(ctx()).udpPort(id);
    }

    public static String udpHost(int id) {
        return net(ctx()).udpHost(id);
    }

    public static void udpSend(int id, byte[] data, String host, int port) throws IOException {
        Ctx c = ctx();
        net(c).udpSend(c, id, data, host, port);
    }

    /** The next datagram: its bytes, and where it came from as {@code host:port} in {@code from[0]}. */
    public static byte[] udpReceive(int id, int timeoutMillis, String[] from) throws IOException {
        Ctx c = ctx();
        Net.Packet p = net(c).udpReceive(c, id, timeoutMillis);
        from[0] = p.fromHost() + ":" + p.fromPort();
        return p.data();
    }

    /** As {@link #udpReceive}, but null at once if nothing is there. */
    public static byte[] udpReceiveNow(int id, String[] from) throws IOException {
        Ctx c = ctx();
        Net.Packet p = net(c).udpReceiveNow(c, id);
        if (p == null) {
            return null;
        }
        from[0] = p.fromHost() + ":" + p.fromPort();
        return p.data();
    }

    public static boolean udpReadable(int id) {
        return net(ctx()).udpReadable(id);
    }

    public static void udpClose(Object socket, int id) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            net(c).udpClose(c, name(c, socket), id);
        }
    }

    public static int localPort(int id) {
        return net(ctx()).endpoint(id).localPort;
    }

    public static int remotePort(int id) {
        return net(ctx()).endpoint(id).remotePort;
    }

    public static String remoteHost(int id) {
        return net(ctx()).endpoint(id).remoteHost;
    }

    public static String localHost(int id) {
        return net(ctx()).endpoint(id).node.host;
    }

    /**
     * Whether no resolver would know {@code host}: a name under {@code invalid}, which RFC 6761 reserves so that it
     * never resolves, anywhere. The run's resolver makes an address for every other name (in 10/8, from the name), so
     * {@code UnknownHostException} can't be met by accident; a name under {@code invalid} meets it on purpose, as on a
     * JVM: a program's handling of an unknown host can be tested.
     */
    public static boolean unresolvable(String host) {
        String h = host.toLowerCase(java.util.Locale.ROOT);
        return h.equals("invalid") || h.endsWith(".invalid") || looksNumeric(h) && !isIpv4(h);
    }

    /** Digits and dots only: an IPv4 address, or no host's name. */
    private static boolean looksNumeric(String host) {
        return !host.isEmpty() && host.chars().allMatch(ch -> ch >= '0' && ch <= '9' || ch == '.');
    }

    /**
     * Whether digits and dots are an IPv4 address as the JDK reads one: up to four numbers, each a byte but the last,
     * which fills what is left ({@code 10.1} is 10.0.0.1). The JDK asks the host's resolver about any other.
     */
    private static boolean isIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (host.length() > 15 || parts.length > 4) {
            return false;
        }
        for (int i = 0; i < parts.length; i++) {
            long most = i < parts.length - 1 ? 255 : (1L << 8 * (5 - parts.length)) - 1;
            if (parts[i].isEmpty() || Long.parseLong(parts[i]) > most) {
                return false;
            }
        }
        return true;
    }

    /**
     * An address for a host name, made without asking a resolver: the name, and an address from it in 10/8. A name
     * under {@code invalid} throws, as a JVM's resolver throws ({@link #unresolvable}).
     */
    public static InetAddress address(String host) throws UnknownHostException {
        if (host == null || host.equals("localhost")) {
            return loopback();
        }
        if (unresolvable(host)) {
            throw unknownHost(host);
        }
        if (host.isEmpty() || looksNumeric(host) || host.contains(":")) {
            // A literal: parsed, not looked up. With a colon it is IPv6 or, as "db:5432" is, the JDK's own refusal.
            return InetAddress.getByName(host);
        }
        try {
            int h = host.hashCode();
            // The last byte tells "node2" from "node3"; 0 is a network's own.
            byte last = (byte) h == 0 ? (byte) 128 : (byte) h;
            InetAddress a = InetAddress.getByAddress(host, new byte[] {10, (byte) (h >>> 16), (byte) (h >>> 8), last});
            Ctx c = Engine.current();
            if (c != null) {
                Machine.of(c)
                        .world
                        .hostNames
                        .putIfAbsent(a.getHostAddress(), host); // For a reverse lookup, later in the run.
            }
            return a;
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException(host, e);
        }
    }

    /**
     * The address of a name the run itself gave (a connection's host, a listener's): one it made an address for, so
     * never one under {@code invalid}; if it were, that is the sandbox's error, not the program's.
     */
    public static InetAddress known(String host) {
        try {
            return address(host);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(host, e);
        }
    }

    /** The loopback as a literal: {@code InetAddress.getLoopbackAddress()} asks the host's interfaces (a native). */
    static InetAddress loopback() {
        try {
            return InetAddress.getByAddress("localhost", new byte[] {127, 0, 0, 1});
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e); // Four bytes are an Inet4Address.
        }
    }

    /** {@code InetAddress.getLoopbackAddress}: the run's loopback, as a literal. */
    @InsteadOf("java.net.InetAddress.getLoopbackAddress")
    public static InetAddress inet_getLoopbackAddress() {
        return loopback();
    }

    /**
     * {@code new InetSocketAddress(host, port)} in the program's code: the run's address for the name, or one left
     * unresolved when the run's resolver refuses it, as the JDK's constructor leaves it; a connect to that throws.
     */
    public static java.net.InetSocketAddress socketAddress(String host, int port) {
        try {
            return new java.net.InetSocketAddress(address(host), port);
        } catch (UnknownHostException e) {
            return java.net.InetSocketAddress.createUnresolved(host, port);
        }
    }

    /**
     * The address for a subclass's {@code super(host, port)}. A name the run's resolver refuses ends the run: only
     * {@code InetSocketAddress} itself can leave one unresolved.
     */
    public static InetAddress superAddress(String host) {
        if (host == null) {
            throw new IllegalArgumentException("hostname can't be null");
        }
        try {
            return address(host);
        } catch (UnknownHostException e) {
            Rt.unsupported("a subclass of java.net.InetSocketAddress with an unresolved name: " + host);
            throw new AssertionError(e);
        }
    }

    /** {@code InetAddress.getByName}: never the host's resolver, and a name under {@code invalid} fails as a JVM's does. */
    @InsteadOf(value = "java.net.InetAddress.getByName", in = InsteadOf.Code.ALL)
    public static InetAddress getByName(String host) throws UnknownHostException {
        return address(host);
    }

    /** {@code InetAddress.getLocalHost}: the calling node's host. */
    @InsteadOf(value = "java.net.InetAddress.getLocalHost", in = InsteadOf.Code.ALL)
    public static InetAddress getLocalHost() {
        Ctx c = Engine.current();
        return known(c == null ? "localhost" : Machine.of(c).world.nodes.node(c).host);
    }

    /** The name an address stands for, without a reverse lookup: the name it was made with, else its literal. */
    public static String hostOf(InetAddress a) {
        if (a == null || a.isLoopbackAddress() || a.isAnyLocalAddress()) {
            return "localhost";
        }
        String s = a.toString();
        int slash = s.indexOf('/');
        if (slash > 0) {
            return s.substring(0, slash);
        }
        // No name attached: the name the run gave this address, if it gave it one (a reverse lookup the run answers).
        Ctx c = Engine.current();
        String named = c == null ? null : Machine.of(c).world.hostNames.get(a.getHostAddress());
        return named != null ? named : a.getHostAddress();
    }

    /** {@code InetSocketAddress.getHostName}: the name it was made with, else its address's, as the run has it. */
    @InsteadOf("java.net.InetSocketAddress#getHostName")
    public static String isa_getHostName(java.net.InetSocketAddress sa) {
        return sa.isUnresolved() || sa.getAddress() == null ? sa.getHostString() : inet_getHostName(sa.getAddress());
    }

    /** {@code URL.equals}, as the JDK's handler has it, hosts compared by their addresses in the run, not the host's resolver. */
    @InsteadOf("java.net.URL#equals")
    public static boolean url_equals(java.net.URL u, Object o) {
        if (!(o instanceof java.net.URL v)) {
            return false;
        }
        if (handlerHas(u, "equals", java.net.URL.class, java.net.URL.class)) {
            return u.equals(o);
        }
        return java.util.Objects.equals(u.getRef(), v.getRef())
                && java.util.Objects.equals(u.getProtocol(), v.getProtocol())
                && java.util.Objects.equals(u.getFile(), v.getFile())
                && port(u) == port(v)
                && sameHost(u.getHost(), v.getHost());
    }

    @InsteadOf("java.net.URL#hashCode")
    public static int url_hashCode(java.net.URL u) {
        if (handlerHas(u, "hashCode", java.net.URL.class)) {
            return u.hashCode();
        }
        String host = u.getHost();
        String where;
        try {
            where = host == null || host.isEmpty()
                    ? ""
                    : address(host.toLowerCase(java.util.Locale.ROOT)).getHostAddress();
        } catch (UnknownHostException e) {
            return -1; // The JDK's own: a host it can't resolve.
        }
        return java.util.Objects.hash(u.getProtocol(), where, port(u), u.getFile(), u.getRef());
    }

    private static final long URL_HANDLER;

    static {
        try {
            URL_HANDLER = nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(
                    java.net.URL.class.getDeclaredField("handler"));
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The class of the handler that the program made {@code u} with ({@code new URL(null, spec, handler)}); null if it is the JDK's. */
    private static Class<?> programsHandler(java.net.URL u) {
        Object handler = nz.rd.determino.internal.host.HostUnsafe.getReference(u, URL_HANDLER);
        return handler == null || JdkClasses.isJdk(handler.getClass()) ? null : handler.getClass();
    }

    /** Whether {@code u}'s handler is the program's, with a {@code method} of its own. */
    private static boolean handlerHas(java.net.URL u, String method, Class<?>... types) {
        for (Class<?> c = programsHandler(u); c != null && !JdkClasses.isJdk(c); c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(method) && java.util.Arrays.equals(m.getParameterTypes(), types)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int port(java.net.URL u) {
        return u.getPort() != -1 ? u.getPort() : u.getDefaultPort();
    }

    private static boolean sameHost(String a, String b) {
        if (a == null || a.isEmpty() || b == null || b.isEmpty()) {
            return (a == null || a.isEmpty()) && (b == null || b.isEmpty());
        }
        if (a.equalsIgnoreCase(b)) {
            return true;
        }
        try {
            return address(a.toLowerCase(java.util.Locale.ROOT)).equals(address(b.toLowerCase(java.util.Locale.ROOT)));
        } catch (UnknownHostException e) {
            return false; // The JDK's own: a host it can't resolve is equal to no other.
        }
    }

    // ---- URLs and names: the JDK's code, kept off the real network ----

    /**
     * The connection of a URL the program opens: of one made with a handler of the program's, or of a protocol the run's own
     * factory gives a handler for, the program's own; of the class path ({@link ClassPath}), the JDK's, which reads the host's class path; of a
     * {@code file:} URL of anywhere else, the run's disk ({@link FileUrls}) and never the host's; of the JDK's own
     * image ({@code jrt:}), the JDK's; of {@code http:}, the run's copy of the JDK's client. Anything else is the JDK's
     * own client on real sockets, refused.
     *
     * @param proxy the one the program names; null for none, which leaves it to the process's selector
     */
    private static java.net.URLConnection open(java.net.URL u, java.net.Proxy proxy) throws java.io.IOException {
        if (programsHandler(u) != null) {
            return proxy == null ? u.openConnection() : u.openConnection(proxy);
        }
        String protocol = u.getProtocol();
        if (JvmGlobals.urlHandler(protocol) != null) {
            return u.openConnection(); // A protocol of the run's own factory's: its handler is the program's code.
        }
        if (protocol.equals("file")) {
            java.nio.file.Path file = hostPath(u);
            return ClassPath.holds(source(), file) ? u.openConnection() : FileUrls.connect(u, file);
        }
        if (protocol.equals("jar")) {
            java.nio.file.Path jar = ClassPath.jarOf(u);
            if (jar == null || !ClassPath.holds(source(), jar)) {
                // A jar of the host's disk, nowhere on the class path.
                Rt.unsupported("opening the jar URL " + u
                        + ": a jar of the host's disk, not on the class path (not modelled)");
            }
            return u.openConnection();
        }
        if (protocol.equals("jrt")) {
            return u.openConnection(); // The JDK's own image: the same on any host.
        }
        if (protocol.equals("http")) {
            return http(u, proxy);
        }
        Rt.unsupported(
                "opening the " + protocol + " URL " + u + ": the JDK's own client, on real sockets (not modelled)");
        return null; // Not reached.
    }

    /** The run's copy of the class whose {@code http:} connections a JVM's handler makes. */
    private static final String HTTP_CONNECTION =
            (Program.SURROGATE + "sun/net/www/protocol/http/HttpURLConnection").replace('/', '.');

    private static java.net.URLConnection http(java.net.URL u, java.net.Proxy proxy) throws java.io.IOException {
        Ctx c = ctx();
        try {
            java.lang.reflect.Constructor<?> made = Class.forName(
                            HTTP_CONNECTION, true, Machine.of(c).world.nodes.node(c).loader)
                    .getConstructor(java.net.URL.class, java.net.Proxy.class);
            java.net.HttpURLConnection connection = (java.net.HttpURLConnection) made.newInstance(u, proxy);
            // The JDK's class, its superclass, has these from the host JVM's defaults.
            connection.setInstanceFollowRedirects(JvmGlobals.httpURLConnection_getFollowRedirects());
            connection.setUseCaches(JvmGlobals.urlConnection_getDefaultUseCaches(connection));
            return connection;
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof java.io.IOException x) {
                throw x;
            }
            if (e.getCause() instanceof RuntimeException x) {
                throw x;
            }
            if (e.getCause() instanceof Error x) {
                throw x; // The run's end among them.
            }
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The file a {@code file:} URL names, as the JDK's handler takes it: its path, decoded. */
    private static java.nio.file.Path hostPath(java.net.URL u) throws java.io.IOException {
        try {
            // Normal: a path that climbs out of a class path entry ("classes/../../etc/passwd") is not in it.
            return java.nio.file.Path.of(u.toURI()).toAbsolutePath().normalize();
        } catch (java.net.URISyntaxException e) {
            // Not a URI: a character the URL didn't escape ("file:/My Files/a.txt"), which the JDK's handler takes.
            java.nio.file.Path p = ClassPath.fileOfUrlPath(u.getPath());
            if (p == null) {
                throw new java.net.MalformedURLException(e.getMessage());
            }
            return p;
        }
    }

    /** The loader the program's classes came from: whose class path is the program's. */
    private static java.lang.ClassLoader source() {
        nz.rd.determino.internal.engine.Ctx c = nz.rd.determino.internal.engine.Engine.current();
        return c == null ? null : Machine.of(c).program.source;
    }

    @InsteadOf("java.net.URL#openConnection")
    public static java.net.URLConnection url_openConnection(java.net.URL u) throws java.io.IOException {
        return open(u, null);
    }

    /** With a proxy, as without: a file, a jar and the JDK's image take no notice of one, as the JDK's don't. */
    @InsteadOf("java.net.URL#openConnection")
    public static java.net.URLConnection url_openConnection(java.net.URL u, java.net.Proxy proxy)
            throws java.io.IOException {
        if (proxy == null) {
            throw new IllegalArgumentException("proxy can not be null"); // The JDK's own.
        }
        return open(u, proxy);
    }

    @InsteadOf("java.net.URL#openStream")
    public static java.io.InputStream url_openStream(java.net.URL u) throws java.io.IOException {
        return open(u, null).getInputStream();
    }

    @InsteadOf("java.net.URL#getContent")
    public static Object url_getContent(java.net.URL u) throws IOException {
        return open(u, null).getContent();
    }

    @SuppressWarnings("rawtypes")
    @InsteadOf("java.net.URL#getContent")
    public static Object url_getContent(java.net.URL u, Class[] classes) throws IOException {
        CrossingsRt.arrays();
        return open(u, null).getContent(classes);
    }

    /** One address for a name, made without a resolver. A name under {@code invalid} throws as {@link #address}. */
    @InsteadOf("java.net.InetAddress.getAllByName")
    public static InetAddress[] inet_getAllByName(String host) throws UnknownHostException {
        return new InetAddress[] {address(host)};
    }

    /** How long the JDK keeps a failed lookup ({@code networkaddress.cache.negative.ttl}'s default, 10 s). */
    static final long NEGATIVE_TTL_NANOS = 10_000_000_000L;

    /**
     * A name the resolver refuses, as a JVM on Linux says it: {@code host: Name or service not known} (glibc's
     * {@code gai_strerror}) from the resolver, then the bare name while the JDK's cache holds the failure, for
     * {@link #NEGATIVE_TTL_NANOS} of the run's time. The cache is the node's: its process's. The failure is kept by
     * any lookup, {@code new InetSocketAddress}'s included, as the JDK's is.
     */
    static UnknownHostException unknownHost(String host) {
        Ctx c = Engine.current();
        Nodes.Node node = c == null ? null : Machine.of(c).world.nodes.node(c);
        if (node != null) {
            long now = c.now();
            Long failed = node.unresolved.get(host);
            if (failed != null && now - failed < NEGATIVE_TTL_NANOS) {
                return new UnknownHostException(host);
            }
            node.unresolved.put(host, now);
        }
        return new UnknownHostException(host + ": Name or service not known");
    }

    /** No reverse lookup: the name an address was made with, else its literal. */
    @InsteadOf("java.net.InetAddress#getHostName")
    public static String inet_getHostName(InetAddress a) {
        return a.isLoopbackAddress() ? "localhost" : hostOf(a);
    }

    @InsteadOf("java.net.InetAddress#getCanonicalHostName")
    public static String inet_getCanonicalHostName(InetAddress a) {
        return inet_getHostName(a);
    }

    /** The calling thread's host: its node's (or its {@code Guest.setHost}'s). */
    public static String currentHost() {
        Ctx c = Engine.current();
        return c == null ? "localhost" : Machine.of(c).world.nodes.node(c).host;
    }

    /** The current run's {@link NetworkInterfaces} preset, by name ({@code TYPICAL} outside a run). */
    public static String interfacesPreset() {
        Ctx c = Engine.current();
        return c == null
                ? NetworkInterfaces.TYPICAL.name()
                : Machine.of(c).config.options().interfaces().name();
    }

    /** A host's MAC address: locally administered, from its name, the same in every run. */
    public static byte[] hostMac(String host) {
        int h = 0x811c9dc5;
        for (int i = 0; i < host.length(); i++) {
            h = (h ^ host.charAt(i)) * 0x01000193;
        }
        int g = h * 0x9e3779b1;
        return new byte[] {0x02, (byte) (h >>> 24), (byte) (h >>> 16), (byte) (h >>> 8), (byte) h, (byte) (g >>> 24)};
    }
}
