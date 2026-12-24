package nz.rd.determino.internal.sandbox;

import static java.net.StandardSocketOptions.IP_MULTICAST_IF;
import static java.net.StandardSocketOptions.IP_MULTICAST_LOOP;
import static java.net.StandardSocketOptions.IP_MULTICAST_TTL;
import static java.net.StandardSocketOptions.IP_TOS;
import static java.net.StandardSocketOptions.SO_BROADCAST;
import static java.net.StandardSocketOptions.SO_KEEPALIVE;
import static java.net.StandardSocketOptions.SO_LINGER;
import static java.net.StandardSocketOptions.SO_RCVBUF;
import static java.net.StandardSocketOptions.SO_REUSEADDR;
import static java.net.StandardSocketOptions.SO_REUSEPORT;
import static java.net.StandardSocketOptions.SO_SNDBUF;
import static java.net.StandardSocketOptions.TCP_NODELAY;
import static jdk.net.ExtendedSocketOptions.IP_DONTFRAGMENT;
import static jdk.net.ExtendedSocketOptions.SO_INCOMING_NAPI_ID;
import static jdk.net.ExtendedSocketOptions.TCP_KEEPCOUNT;
import static jdk.net.ExtendedSocketOptions.TCP_KEEPIDLE;
import static jdk.net.ExtendedSocketOptions.TCP_KEEPINTERVAL;
import static jdk.net.ExtendedSocketOptions.TCP_QUICKACK;

import java.net.SocketOption;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the socket channels' stand-ins ({@code SocketChannel}, {@code ServerSocketChannel}, {@code DatagramChannel})
 * share of {@code setOption}, {@code getOption} and {@code supportedOptions}, as the JDK's channels have them on
 * Linux (JDK 21 and 25): the same options supported, an option the channel doesn't support refused by name, a value
 * of the wrong kind too, and one never set reading back as the JDK's default for it. The buffer sizes are the
 * {@code Socket} view's (a Linux stack's). Left out: the socket channel's {@code SO_OOBINLINE}, the JDK's own
 * internal option, which a program can't name.
 */
public final class ChannelOptions {
    private ChannelOptions() {}

    /**
     * Options in the order given: an option's hash is the host JVM's identity hash, so a {@code Set.of} would list
     * them in an order of its own on each JVM.
     */
    public static Set<SocketOption<?>> set(SocketOption<?>... options) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(List.of(options)));
    }

    /** A {@code SocketChannel}'s, as {@code SocketChannelImpl} gives them. */
    public static final Set<SocketOption<?>> SOCKET = set(
            TCP_NODELAY,
            SO_KEEPALIVE,
            SO_REUSEPORT,
            SO_REUSEADDR,
            IP_TOS,
            SO_SNDBUF,
            SO_RCVBUF,
            SO_LINGER,
            TCP_QUICKACK,
            SO_INCOMING_NAPI_ID,
            TCP_KEEPCOUNT,
            TCP_KEEPIDLE,
            TCP_KEEPINTERVAL);

    /** A {@code ServerSocketChannel}'s. */
    public static final Set<SocketOption<?>> SERVER = set(
            SO_RCVBUF,
            SO_REUSEPORT,
            SO_REUSEADDR,
            SO_INCOMING_NAPI_ID,
            TCP_KEEPCOUNT,
            TCP_KEEPIDLE,
            TCP_KEEPINTERVAL,
            TCP_QUICKACK);

    /** A {@code DatagramChannel}'s. */
    public static final Set<SocketOption<?>> DATAGRAM = set(
            SO_RCVBUF,
            SO_BROADCAST,
            SO_REUSEPORT,
            SO_INCOMING_NAPI_ID,
            IP_DONTFRAGMENT,
            IP_MULTICAST_LOOP,
            SO_REUSEADDR,
            IP_TOS,
            SO_SNDBUF,
            IP_MULTICAST_IF,
            IP_MULTICAST_TTL);

    /** A {@code java.net.Socket}'s, of those that the JDK's has. */
    public static final Set<SocketOption<?>> CLASSIC_SOCKET =
            set(SO_KEEPALIVE, SO_SNDBUF, SO_RCVBUF, SO_REUSEADDR, SO_LINGER, TCP_NODELAY, IP_TOS);

    /** A {@code java.net.ServerSocket}'s. */
    public static final Set<SocketOption<?>> CLASSIC_SERVER =
            set(SO_RCVBUF, SO_REUSEADDR, IP_TOS);

    /** A {@code java.net.DatagramSocket}'s. */
    public static final Set<SocketOption<?>> CLASSIC_DATAGRAM =
            set(SO_RCVBUF, SO_SNDBUF, SO_REUSEADDR, SO_BROADCAST, IP_TOS);

    /** The JDK's defaults for an option never set, beyond {@code false} for a boolean one. */
    private static final Map<SocketOption<?>, Object> DEFAULTS = Map.of(
            SO_RCVBUF, 65536,
            SO_SNDBUF, 65536,
            SO_LINGER, -1,
            IP_TOS, 0,
            TCP_QUICKACK, true,
            SO_INCOMING_NAPI_ID, 0,
            TCP_KEEPCOUNT, 9,
            TCP_KEEPIDLE, 7200,
            TCP_KEEPINTERVAL, 75,
            IP_MULTICAST_TTL, 1);

    /** Whether {@code name} is one of {@code supported} and {@code value} is of its kind, as the JDK insists. */
    public static <T> void check(Set<SocketOption<?>> supported, SocketOption<T> name, T value) {
        supported(supported, name);
        if (!name.type().isInstance(value)) {
            throw new IllegalArgumentException("Invalid value '" + value + "'");
        }
    }

    /** Whether {@code name} is one of {@code supported}, as the JDK's {@code getOption} and {@code setOption} insist. */
    public static void supported(Set<SocketOption<?>> supported, SocketOption<?> name) {
        if (name == null) {
            throw new NullPointerException("'name' is null");
        }
        if (!supported.contains(name)) {
            throw new UnsupportedOperationException("'" + name + "' not supported");
        }
    }

    /** An option never set: what the JDK reports for one. A server channel reuses its address, as the JDK's does. */
    public static Object defaultOf(boolean server, SocketOption<?> name) {
        if (name == SO_REUSEADDR) {
            return server;
        }
        if (name == IP_MULTICAST_LOOP) {
            return true;
        }
        Object d = DEFAULTS.get(name);
        return d != null ? d : name.type() == Boolean.class ? Boolean.FALSE : null;
    }
}
