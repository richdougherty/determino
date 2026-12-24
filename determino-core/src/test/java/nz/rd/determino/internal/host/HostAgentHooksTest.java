package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Each class of the JDK that the host agent hooks a method of has that method on the JDK that runs this: a JDK that calls it
 * something else (VerifyAccess.isTypeVisible is ensureTypeVisible in JDK 25) would run without the hook, in silence.
 */
class HostAgentHooksTest {
    @Test
    void eachClassToHookIsHooked() throws Exception {
        List<String> without = new ArrayList<>();
        List<String> tls = new ArrayList<>();
        try (Stream<Path> files = Files.walk(FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules"))) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
                String name = file.subpath(2, file.getNameCount()).toString().replaceAll("\\.class$", "");
                if (!HostAgent.Rewrite.wanted(name)) {
                    continue;
                }
                boolean hooked =
                        new HostAgent.Rewrite().transform(null, null, name, null, null, Files.readAllBytes(file)) != null;
                if (name.startsWith("sun/security/ssl/")) {
                    if (hooked) { // One that reads the clock: most don't.
                        tls.add(name.substring("sun/security/ssl/".length()));
                    }
                } else if (!hooked) {
                    without.add(name);
                }
            }
        }
        // JDK 21's java.text asks nothing of a format's package.
        without.removeIf(name -> Runtime.version().feature() < 25 && name.startsWith("java/text/"));
        assertEquals(List.of(), without);
        assertTrue(
                tls.containsAll(List.of(
                        "PreSharedKeyExtension$CHPreSharedKeyProducer",
                        "SSLSessionContextImpl",
                        "SSLSessionImpl",
                        "SessionTicketExtension$StatelessKey")),
                () -> "TLS: " + tls);
    }
}
