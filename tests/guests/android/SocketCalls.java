import java.io.FileDescriptor;
import java.lang.reflect.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * The calls of sockets as android.system.Os makes them, and what java.net says of names, interfaces and groups.
 * What a release of Linux does differently from the next is left out: listening after a connection failed.
 */
public class SocketCalls {
    interface Part {
        void run() throws Throwable;
    }

    static final Class<?> OS, CONSTANTS;
    static final InetAddress V4, V6, ANY_V4, ANY_V6;

    static {
        try {
            OS = Class.forName("android.system.Os");
            CONSTANTS = Class.forName("android.system.OsConstants");
            V4 = InetAddress.getByName("127.0.0.1");
            V6 = InetAddress.getByName("::1");
            ANY_V4 = InetAddress.getByName("0.0.0.0");
            ANY_V6 = InetAddress.getByName("::");
        } catch (Exception e) {
            throw new Error(e);
        }
    }

    static final int INET = number("AF_INET"), INET6 = number("AF_INET6"), UNIX = number("AF_UNIX");
    static final int STREAM = number("SOCK_STREAM"), DATAGRAM = number("SOCK_DGRAM");
    static final int TCP = number("IPPROTO_TCP"), UDP = number("IPPROTO_UDP");
    static final int URGENT = number("MSG_OOB"), PEEK = number("MSG_PEEK"), WHOLE = number("MSG_TRUNC");
    static final int AT_ONCE = 0x40, NO_SIGNAL = 0x4000;

    static int number(String name) {
        try {
            return CONSTANTS.getDeclaredField(name).getInt(null);
        } catch (ReflectiveOperationException e) {
            return Integer.MIN_VALUE;
        }
    }

    static Object told(Object o) throws Exception {
        if (o instanceof Object[]) {
            List<Object> all = new ArrayList<>();
            for (Object x : (Object[]) o) all.add(told(x));
            return all;
        }
        if (o instanceof byte[]) return Arrays.toString((byte[]) o);
        if (o instanceof FileDescriptor) return "fd";
        if (o == null || !o.getClass().getName().startsWith("android.system.Struct")) return String.valueOf(o);
        StringBuilder all = new StringBuilder(o.getClass().getSimpleName()).append('{');
        Field[] fields = o.getClass().getDeclaredFields();
        Arrays.sort(fields, Comparator.comparing(Field::getName));
        for (Field f : fields) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            all.append(f.getName()).append('=').append(told(f.get(o))).append(' ');
        }
        return all.append('}');
    }

    /** Ports that the system chose have no number here. */
    static String masked(Object o) {
        String port = "(?<![0-9])(3[2-9][0-9]{3}|[45][0-9]{4}|6[0-5][0-9]{3})(?![0-9])";
        return String.valueOf(o).replaceAll(port, "PORT");
    }

    static boolean fits(Class<?>[] types, Object[] given) {
        if (types.length != given.length) return false;
        for (int i = 0; i < types.length; i++) {
            boolean fits = given[i] == null ? !types[i].isPrimitive() : types[i].isInstance(given[i]);
            if (!fits && !(types[i] == int.class && given[i] instanceof Integer)) return false;
        }
        return true;
    }

    static Object call(String name, Object... given) throws Throwable {
        for (Method m : OS.getDeclaredMethods()) {
            if (!m.getName().equals(name) || !fits(m.getParameterTypes(), given)) continue;
            m.setAccessible(true);
            try {
                return m.invoke(null, given);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
        throw new Error("no " + name);
    }

    /** Makes the call and prints what came of it. */
    static Object os(String name, Object... given) {
        Object got = null;
        String text;
        try {
            got = call(name, given);
            text = String.valueOf(told(got));
        } catch (Throwable e) {
            text = e + (e.getCause() == null ? "" : " / " + e.getCause());
        }
        StringBuilder line = new StringBuilder(name).append('(');
        for (Object o : given) {
            if (o instanceof FileDescriptor) continue;
            line.append(o instanceof byte[] ? ((byte[]) o).length + " bytes" : o).append(' ');
        }
        System.out.println(masked(line.append(") ").append(text)));
        return got;
    }

    static FileDescriptor socket(int family, int kind) {
        return (FileDescriptor) os("socket", family, kind, 0);
    }

    static int port(FileDescriptor of) throws Throwable {
        return ((InetSocketAddress) call("getsockname", of)).getPort();
    }

    static void interfaces() throws Throwable {
        os("getifaddrs");
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            System.out.println(n + " " + n.getIndex() + " " + n.getMTU() + " " + n.isUp() + n.isLoopback());
            System.out.println(n.isPointToPoint() + " " + n.isVirtual() + n.supportsMulticast() + n.getParent());
            System.out.println(Arrays.toString(n.getHardwareAddress()) + " " + n.getInterfaceAddresses());
            System.out.println(Collections.list(n.getInetAddresses()) + " " + Collections.list(n.getSubInterfaces()));
        }
        System.out.println(NetworkInterface.getByInetAddress(V6) + " " + NetworkInterface.getByInetAddress(V4));
        System.out.println(NetworkInterface.getByIndex(1) + " " + NetworkInterface.getByIndex(7));
        System.out.println(NetworkInterface.getByName("nope"));
        for (int i = -1; i < 4; i++) os("if_indextoname", i);
        for (String s : new String[] {"lo", "eth0", "nope", "", "averyveryverylongnameindeed"}) os("if_nametoindex", s);
    }

    static void kinds() {
        int[] kinds = {STREAM, DATAGRAM, 0, 99, STREAM | number("SOCK_NONBLOCK"), DATAGRAM | number("SOCK_CLOEXEC")};
        for (int family : new int[] {INET, INET6, UNIX, 0, 99, -1}) {
            for (int kind : kinds) {
                for (int protocol : new int[] {0, TCP, UDP}) {
                    // Datagrams by a path aren't modelled.
                    if (family == UNIX && (kind & 15) == DATAGRAM && protocol == 0) continue;
                    os("socket", family, kind, protocol);
                }
            }
        }
    }

    static void options(FileDescriptor s, String level, int value, String... names) {
        for (String name : names) {
            System.out.print(name + " ");
            os("getsockoptInt", s, number(level), number(name));
            os("setsockoptInt", s, number(level), number(name), value);
            os("getsockoptInt", s, number(level), number(name));
        }
    }

    static void options() {
        for (int kind : new int[] {STREAM, DATAGRAM}) {
            FileDescriptor s = socket(INET6, kind);
            options(s, "SOL_SOCKET", 1, "SO_TYPE", "SO_DOMAIN", "SO_PROTOCOL", "SO_ERROR", "SO_BROADCAST", "SO_KEEPALIVE");
            options(s, "SOL_SOCKET", 1, "SO_REUSEADDR", "SO_OOBINLINE", "SO_RCVLOWAT", "SO_SNDLOWAT", "SO_DONTROUTE");
            options(s, "SOL_SOCKET", 1, "SO_DEBUG", "SO_PASSCRED");
            for (int value : new int[] {1, -1, 300}) {
                options(s, "IPPROTO_IPV6", value, "IPV6_V6ONLY", "IPV6_UNICAST_HOPS", "IPV6_MULTICAST_HOPS");
                options(s, "IPPROTO_IPV6", value, "IPV6_MULTICAST_LOOP", "IPV6_TCLASS", "IPV6_RECVTCLASS");
                options(s, "IPPROTO_IPV6", value, "IPV6_RECVPKTINFO");
                options(s, "IPPROTO_IP", value, "IP_TOS", "IP_TTL", "IP_MULTICAST_TTL", "IP_MULTICAST_LOOP");
                options(s, "IPPROTO_IP", value, "IP_MULTICAST_ALL", "IP_RECVTOS");
            }
            options(s, "IPPROTO_TCP", 3, "TCP_NODELAY", "TCP_USER_TIMEOUT");
            options(s, "IPPROTO_TCP", -1, "TCP_NODELAY", "TCP_USER_TIMEOUT");
            os("getsockoptInt", s, number("SOL_SOCKET"), 9999);
            os("getsockoptInt", s, 77, 1);
        }
    }

    static void addresses() {
        for (int family : new int[] {INET, INET6}) {
            for (int kind : new int[] {STREAM, DATAGRAM}) {
                for (InetAddress a : new InetAddress[] {V4, V6, ANY_V4, ANY_V6}) {
                    FileDescriptor s = socket(family, kind);
                    os("getsockname", s);
                    os("getpeername", s);
                    for (int i = 0; i < 2; i++) {
                        os("bind", s, a, 0);
                        os("getsockname", s);
                    }
                    for (int i = 0; i < 2; i++) {
                        os("connect", s, a, 1);
                        os("getsockname", s);
                        os("getpeername", s);
                    }
                    // Without an address of its own.
                    s = socket(family, kind);
                    os("connect", s, a, 1);
                    os("getsockname", s);
                }
                FileDescriptor s = socket(family, kind);
                os("accept", s, null);
                os("shutdown", s, 9);
                os("shutdown", s, number("SHUT_RD"));
                os("listen", s, 1);
                os("getsockname", s);
                os("connect", s, V4, 1);
                os("shutdown", s, number("SHUT_RDWR"));
            }
        }
    }

    static void receives(FileDescriptor from, int count, int flags) {
        byte[] to = new byte[count];
        InetSocketAddress who = new InetSocketAddress(0);
        Integer got = (Integer) os("recvfrom", from, to, 0, count, flags, who);
        int length = got == null ? 0 : Math.max(0, Math.min(count, got));
        System.out.println("  " + new String(to, 0, length) + masked(" from " + who));
    }

    static void sends(FileDescriptor by, String text, int flags, InetAddress to, int port) {
        os("sendto", by, text.getBytes(), 0, text.length(), flags, to, port);
    }

    static void soon() throws InterruptedException {
        Thread.sleep(50);
    }

    static void streams() throws Throwable {
        FileDescriptor listens = socket(INET6, STREAM), a = socket(INET6, STREAM);
        os("bind", listens, V6, 0);
        os("listen", listens, 5);
        os("connect", a, V6, port(listens));
        InetSocketAddress who = new InetSocketAddress(0);
        FileDescriptor b = (FileDescriptor) os("accept", listens, who);
        System.out.println(masked(who));
        sends(a, "abc", URGENT, null, 0);
        soon();
        for (int flags : new int[] {PEEK, 0, URGENT | PEEK, URGENT, URGENT, AT_ONCE}) receives(b, 9, flags);
        sends(a, "def", NO_SIGNAL | AT_ONCE, null, 0);
        soon();
        receives(b, 2, PEEK);
        receives(b, 2, AT_ONCE);
        receives(b, 0, 0);
        receives(b, 9, AT_ONCE);
        receives(b, 0, AT_ONCE);
        for (int i = 0; i < 2; i++) {
            sends(a, "de", URGENT, null, 0);
            sends(a, "fgh", 0, null, 0);
            soon();
            for (int j = 0; j < 3; j++) receives(b, 9, AT_ONCE);
            os("setsockoptInt", b, number("SOL_SOCKET"), number("SO_OOBINLINE"), 1);
        }
        receives(b, 9, URGENT);
        sends(a, "xyz", 0, V6, 9);
        sends(a, "", URGENT, null, 0);
        soon();
        receives(b, 9, AT_ONCE);
        os("shutdown", a, number("SHUT_WR"));
        sends(a, "no", NO_SIGNAL, null, 0);
        soon();
        receives(b, 4, AT_ONCE);
        receives(b, 0, AT_ONCE);
    }

    static void datagrams() throws Throwable {
        FileDescriptor a = socket(INET6, DATAGRAM), b = socket(INET6, DATAGRAM);
        os("bind", b, V6, 0);
        for (int flags : new int[] {0, URGENT, AT_ONCE, NO_SIGNAL}) {
            sends(a, "hello", flags, V6, port(b));
            soon();
        }
        receives(b, 3, PEEK | AT_ONCE);
        receives(b, 3, PEEK | WHOLE | AT_ONCE);
        receives(b, 3, WHOLE | AT_ONCE);
        for (int flags : new int[] {URGENT, 0, 0, 0}) receives(b, 9, flags | AT_ONCE);
        sends(a, "x", 0, null, 0);
        sends(a, "x", 0, V6, 0);
        sends(a, "x", 0, V4, 9);
        os("sendto", a, new byte[70_000], 0, 70_000, 0, V6, 9);
        os("sendto", a, null, 0, 1, 0, V6, 9);
        ByteBuffer direct = ByteBuffer.allocateDirect(4), heap = ByteBuffer.allocate(9);
        direct.put("wxyz".getBytes()).flip();
        os("sendto", a, direct, 0, V6, port(b));
        soon();
        heap.position(2);
        InetSocketAddress who = new InetSocketAddress(0);
        os("recvfrom", b, heap, 0, who);
        System.out.println(direct + " " + heap + masked(who));
        FileDescriptor four = socket(INET, DATAGRAM);
        sends(four, "x", 0, V6, 9);
        sends(four, "x", 0, ANY_V4, 9);
        os("getsockname", four);
    }

    static void names() throws Throwable {
        String[] all = {
            "localhost", "LOCALHOST", "localhost.", "ip6-localhost", "127.0.0.1", "::1", "[::1]", "::ffff:1.2.3.4", "1.2.3",
            "256.1.1.1", "0x7f.1", "1", " 1.2.3.4", "a b", "nobody.invalid", "", "fe80::1%lo", "fe80::1%1", "fe80::1%eth0",
            "fe80::1%nope", "fe80::1%", "fe80::1%7", "::1%lo", "::1%1", "ff02::1%2", "ff05::1%lo"
        };
        for (String s : all) {
            try {
                System.out.println("'" + s + "' " + Arrays.toString(InetAddress.getAllByName(s)));
            } catch (UnknownHostException e) {
                System.out.println(e + " / " + e.getCause());
            }
            os("inet_pton", INET, s);
            os("inet_pton", INET6, s);
        }
        InetAddress nobody = InetAddress.getByName("fe80::5");
        for (InetAddress a : new InetAddress[] {V4, V6, ANY_V4, ANY_V6, nobody, InetAddress.getByName("fe80::5%2")}) {
            for (int flags : new int[] {0, number("NI_NUMERICHOST"), number("NI_NAMEREQD")}) os("getnameinfo", a, flags);
        }
        InetAddress other = InetAddress.getByName("10.9.8.7");
        System.out.println(V4.getHostName() + " " + V6.getCanonicalHostName() + " " + other.getHostName());
        System.out.println(InetAddress.getLocalHost());
    }

    static void group(String address, String by) throws Throwable {
        InetSocketAddress group = new InetSocketAddress(InetAddress.getByName(address), 0);
        NetworkInterface n = NetworkInterface.getByName(by);
        MulticastSocket s = new MulticastSocket(0);
        System.out.println(s.getNetworkInterface() + " " + s.getInterface());
        System.out.println(s.getTimeToLive() + " " + s.getLoopbackMode());
        s.setNetworkInterface(n);
        System.out.println(s.getNetworkInterface().getName() + " " + s.getInterface());
        Part joins = () -> s.joinGroup(group, n), leaves = () -> s.leaveGroup(group, n);
        part("joins", joins);
        part("joins again", joins);
        s.setSoTimeout(200);
        part("speaks", () -> {
            s.send(new DatagramPacket("hey".getBytes(), 3, group.getAddress(), s.getLocalPort()));
            DatagramPacket p = new DatagramPacket(new byte[9], 9);
            s.receive(p);
            System.out.println(p.getLength() + " from " + masked(p.getSocketAddress()));
        });
        part("leaves", leaves);
        part("leaves again", leaves);
        s.close();
    }

    static void part(String name, Part p) {
        System.out.println("-- " + name);
        try {
            p.run();
        } catch (Throwable e) {
            System.out.println(e);
        }
    }

    public static void main(String[] args) {
        part("interfaces", SocketCalls::interfaces);
        part("kinds", SocketCalls::kinds);
        part("options", SocketCalls::options);
        part("addresses", SocketCalls::addresses);
        part("streams", SocketCalls::streams);
        part("datagrams", SocketCalls::datagrams);
        part("names", SocketCalls::names);
        part("a group of IPv4", () -> group("230.1.2.3", "eth0"));
        part("a group of IPv6", () -> group("ff02::1:5", "eth0"));
        part("a group by the machine's own interface", () -> group("ff02::1:5", "lo"));
        System.exit(0);
    }
}
