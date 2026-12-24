package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;

/**
 * What a JVM on Linux says of a program: as it was written down ({@code on-linux/}, from the JVM itself, not from a run), and
 * as the JVM of these tests says now if its host is Linux. A run is a Linux machine on every host, so elsewhere it is still to
 * say the same, but the JVM there says other things: on Windows of its paths and of what the system refuses, on macOS of how
 * much a socket holds and why a name has no address.
 */
final class OnLinux {
    private OnLinux() {}

    private static final boolean LINUX = System.getProperty("os.name").equals("Linux");

    static void same(String program, Callable<String> jvm, String run) throws Exception {
        assertEquals(written(program), run);
        if (LINUX) {
            assertEquals(jvm.call(), run);
        }
    }

    /** {@code PROGRAM-jdkN.txt} for a JDK that says something else than JDK 21. */
    private static String written(String program) throws IOException {
        String jdk = "/on-linux/" + program + "-jdk" + Runtime.version().feature() + ".txt";
        String file = OnLinux.class.getResource(jdk) != null ? jdk : "/on-linux/" + program + ".txt";
        try (InputStream in = OnLinux.class.getResourceAsStream(file)) {
            assertNotNull(in, "no " + file);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }
}
