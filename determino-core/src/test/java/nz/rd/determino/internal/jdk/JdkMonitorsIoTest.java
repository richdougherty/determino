package nz.rd.determino.internal.jdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * java.io's streams in {@link JdkMonitors}: the host agent makes their {@code monitorenter}s the run's, but not their
 * synchronized methods, which JDK 25's {@code BufferedInputStream} and {@code BufferedOutputStream} lock in (JDK 21's
 * took an {@code InternalLock}). By what the running JDK's classes have.
 */
class JdkMonitorsIoTest {
    private static boolean hasSynchronizedMethods(Class<?> c) {
        return Stream.of(c.getDeclaredMethods()).anyMatch(m -> Modifier.isSynchronized(m.getModifiers()));
    }

    @Test
    void aBufferedStreamsSynchronizedMethodsAreTheRunsWhereItHasThem() throws Exception {
        boolean sync = hasSynchronizedMethods(BufferedOutputStream.class);
        assertEquals(Runtime.version().feature() >= 25, sync, "JDK 25's BufferedOutputStream is synchronized");
        BufferedOutputStream out = new BufferedOutputStream(new ByteArrayOutputStream());
        JdkMonitors.Policy p = JdkMonitors.of(BufferedOutputStream.class);
        assertEquals(!sync, p.none());
        if (sync) {
            assertSame(out, p.lock(out, "write([BII)V"));
            // FilterOutputStream.write(byte[]) calls write(byte[], int, int), the buffered stream's.
            assertSame(out, p.lock(out, "write([B)V"));
            assertNull(p.lock(out, "toString()Ljava/lang/String;"));
        }
        BufferedInputStream in = new BufferedInputStream(new ByteArrayInputStream(new byte[1]));
        JdkMonitors.Policy q = JdkMonitors.of(BufferedInputStream.class);
        assertEquals(!hasSynchronizedMethods(BufferedInputStream.class), q.none());
        if (!q.none()) {
            assertSame(in, q.lock(in, "read([BII)I"));
        }
    }

    @Test
    void streamsTheAgentDoesntCoverStayOutsideTheirMonitors() {
        // Synchronized on both JDKs, but the agent doesn't cover them: ByteArrayInputStream's take no steps under the
        // monitor, and the piped streams wait on theirs.
        assertTrue(hasSynchronizedMethods(ByteArrayInputStream.class));
        assertTrue(JdkMonitors.of(ByteArrayInputStream.class).none());
        assertTrue(JdkMonitors.of(PipedInputStream.class).none());
    }
}
