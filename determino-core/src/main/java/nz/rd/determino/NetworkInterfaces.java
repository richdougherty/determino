package nz.rd.determino;

/**
 * The network interfaces each simulated host has ({@code java.net.NetworkInterface}, the sandbox's own: the real
 * machine's are never read). Code that derives an id from a MAC address (network channel ids, ObjectId
 * and Snowflake generators, cluster node ids) or picks an address by walking interfaces depends on this; each preset
 * is something real machines have. See {@link Sandbox#networkInterfaces}.
 */
public enum NetworkInterfaces {
    /** {@code lo} (127.0.0.1, ::1; no MAC) and {@code eth0} (the host's address, a MAC derived from its name, unique per host). */
    TYPICAL,
    /** Only {@code lo}: a container started with no network, or a laptop on a plane. */
    LOOPBACK_ONLY,
    /** None at all: {@code getNetworkInterfaces()} throws, as the JDK's does when the OS lists none. */
    NONE,
    /** {@code eth0} has no MAC ({@code getHardwareAddress()} null): tunnels, some virtual interfaces. */
    NO_MAC,
    /** {@code eth0}'s MAC is all zeros, as some VMs and bridges report. */
    ZERO_MAC,
    /** Every host's {@code eth0} has the same MAC: cloned VMs, containers on one bridge. Ids derived from the MAC collide across hosts. */
    SAME_MAC,
    /** {@code eth0}'s {@code getHardwareAddress()} throws SocketException, as it can when the interface goes away mid-call. */
    MAC_FAILS,
    /** {@code eth0} is down ({@code isUp()} false), with its address and MAC still listed. */
    DOWN
}
