package nz.rd.determino.internal.scope;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The {@code jdk} scope: the JDK's classes by their own names and by their copies', broader than any package. */
class ScopeFormsTest {
    @Test
    void jdkNamesTheJdksClassesAndTheirCopies() {
        Scope jdk = Scope.classes("jdk", "dependencyOrdering");
        assertTrue(jdk.matchesClass("java.util.HashMap"));
        assertTrue(jdk.matchesClass("java.util.HashMap$Node"));
        assertTrue(jdk.matchesClass("jdk.internal.misc.Unsafe"));
        assertTrue(jdk.matchesClass("org.w3c.dom.Node"), "java.xml's");
        assertTrue(jdk.matchesClass("determino.surrogate.java.util.HashMap"));
        assertFalse(jdk.matchesClass("com.acme.Foo"));
        assertFalse(jdk.matchesClass("javax.annotation.Nonnull"), "a jar's, not the JDK's");
    }

    @Test
    void jdkIsCloserThanEverythingAndBroaderThanAPackage() {
        Scope jdk = Scope.parse("jdk");
        assertTrue(jdk.compareTo(Scope.parse("**")) > 0);
        assertTrue(jdk.compareTo(Scope.parse("java.util.*")) < 0);
        assertTrue(jdk.compareTo(Scope.parse("java.**")) < 0);
    }
}
