package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** {@link SiteRewriter#usesSecurityApis}: the one-pass scan finds each prefix anywhere, and nothing short of one. */
class UsesSecurityApisTest {
    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    void eachPrefixIsFoundAnywhere() {
        assertTrue(SiteRewriter.usesSecurityApis(bytes("java/security/MessageDigest")));
        assertTrue(SiteRewriter.usesSecurityApis(bytes("\u00ca\u00fe\u00ba\u00be..Ljavax/crypto/Cipher;")));
        assertTrue(SiteRewriter.usesSecurityApis(bytes("java/lang/String\u0001javax/net/ssl/")));
        assertTrue(SiteRewriter.usesSecurityApis(bytes("jajavjava/security/")));
    }

    @Test
    void nothingShortOfAPrefixCounts() {
        assertFalse(SiteRewriter.usesSecurityApis(bytes("java/lang/String java/util/List javax/swing/")));
        assertFalse(SiteRewriter.usesSecurityApis(bytes("java/securit")));
        assertFalse(SiteRewriter.usesSecurityApis(bytes("javax/net/ss")));
        assertFalse(SiteRewriter.usesSecurityApis(bytes("jav")));
        assertFalse(SiteRewriter.usesSecurityApis(new byte[0]));
    }
}
