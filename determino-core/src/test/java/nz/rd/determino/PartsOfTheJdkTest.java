package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.jdk.PartsOfTheJdk;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the JDK reads from its own installation for a program isn't real I/O to stop: it is the same in every run. Groovy and
 * Spring list the JDK's modules, and each TLS context reads its trust store.
 */
class PartsOfTheJdkTest {
    @ParameterizedTest
    @Tag("reproducer")
    @ValueSource(
            strings = {
                "modules",
                "modulesByReflection",
                "moduleContents",
                "configuration",
                "tls",
                "defaultTls",
                "httpClient",
                "trustedIssuers",
                "providers",
                "zones",
                "currencies",
                "services",
                "classFile",
                "xml"
            })
    void aRunHasTheJdksOwn(String program) throws Exception {
        assertEquals("true", PartsOfTheJdk.class.getMethod(program).invoke(null), "on this JVM");
        for (String treated : new String[] {null, "java.util.concurrent.**"}) {
            Scenario s = Scenario.of(PartsOfTheJdk.class, program);
            s = treated == null ? s : s.treat(Treatment.UNDER_TEST, treated);
            assertEquals("true", s.run(Oracle.usual()).label(), "treated: " + treated);
        }
    }

    /**
     * A known limit, which docs/guide.md tells of: the JDK reads the property of the JVM, not the run's, so a run has
     * the JDK's trust store where a JVM has the one that the program names.
     */
    @Test
    void aTrustStoreThatTheProgramNamesByThePropertyIsNotRead() throws Exception {
        assertEquals("the program's", PartsOfTheJdk.trustStoreOfTheProgram());
        assertEquals(
                "the JDK's",
                Scenario.of(PartsOfTheJdk.class, "trustStoreOfTheProgram")
                        .run(Oracle.usual())
                        .label());
    }

    /** An empty store on the host's disk: read, it would leave the run with no issuers. */
    @Test
    void aProgramCantNameAFileOfTheHostsAsItsTrustStore(@TempDir Path host) throws Exception {
        Path store = host.resolve("empty.p12");
        KeyStore empty = KeyStore.getInstance("PKCS12");
        empty.load(null, null);
        try (var out = Files.newOutputStream(store)) {
            empty.store(out, new char[0]);
        }
        assertEquals(
                "true",
                Scenario.of(PartsOfTheJdk.class, "trustStoreNamedByTheProgram", store.toString())
                        .run(Oracle.usual())
                        .label());
    }
}
