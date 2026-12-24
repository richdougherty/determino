package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** The escape detector's first classification of a JDK class ({@link Escapes#kind}). */
class EscapesKindTest {
    @Test
    void theKernelByName() {
        assertEquals("kernel", Escapes.kind("java.lang.Thread$State"));
        assertEquals("kernel", Escapes.kind("java.lang.IllegalStateException"));
        assertEquals("kernel", Escapes.kind("java.lang.invoke.LambdaForm$Name"));
        assertEquals("kernel", Escapes.kind("jdk.internal.misc.Unsafe"));
        assertEquals("reviewed", Escapes.kind("java.lang.ThreadLocal"), "not a kernel class by name");
    }

    @Test
    void reviewedInTheTablesOrNamedByTheRewriting() {
        assertEquals("reviewed", Escapes.kind("java.util.ArrayList$Itr"), "PURE");
        assertEquals("reviewed", Escapes.kind("java.util.concurrent.locks.ReentrantLock"), "SYNC");
        // HostCalls names it in a key with a member, "java/util/TimeZone.getDefault()Ljava/util/TimeZone;".
        assertEquals("reviewed", Escapes.kind("java.util.TimeZone"));
        assertEquals("reviewed", Escapes.kind("java.net.InetAddress$InetAddressHolder"), "a nested class of one named");
    }

    @Test
    void unreviewed() {
        assertEquals("unreviewed", Escapes.kind("java.awt.Color"));
        // HostCalls tests for the prefix "java/time/"; that names no class (java.time is PURE anyway).
        assertEquals("unreviewed", Escapes.kind("sun.util.calendar.ZoneInfoFile"));
    }
}
