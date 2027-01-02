import java.io.*;
import java.math.BigInteger;
import java.security.*;
import java.security.cert.Certificate;
import java.security.cert.*;
import java.util.*;

/** Certificates, revocation lists and bundles of them, as programs read them. */
public class Papers {
    static final String ROOT = ""
            + "MIIDIDCCAgigAwIBAgIBATANBgkqhkiG9w0BAQsFADAwMQswCQYDVQQGEwJOWjESMBAGA1UECgwJRGV0ZXJtaW5vMQ0wCwYDVQQDDARSb290MB4XDTIwMDEw"
            + "MjAzMDQwNVoXDTQ5MTIzMTIzNTk1OVowMDELMAkGA1UEBhMCTloxEjAQBgNVBAoMCURldGVybWlubzENMAsGA1UEAwwEUm9vdDCCASIwDQYJKoZIhvcNAQEB"
            + "BQADggEPADCCAQoCggEBAJL68Flg6kpbKpa1/ipFsv6ZjpK4NbHbAQpxVMKd6CW8WLliOwTPv6qw5KEBRrW2oIU6qpx9XeVmqmLq+sJrJANAp0Fgg27Xh/Qx"
            + "S+P9d7JnCVk3521hCIsRNzFazNgU1UwWB78hTmTn3ZF3J1qHCt8td9P4kD2/eF66cwj6e/Ydtij91/9HmtCq0AxZEzgDygPq//5j9nXwjT5fPerU4pmu65/U"
            + "ifcrkJE192qdb4r33TRjx/oALY5LdfTQ19kV18uQhqAQm4UcYPBH0VIYW1NrfrYSeN3reqwBkO5TzGEfnR0cS1tmbWNe7NoR4ZIvRdh6iGF/1Z3jEbKf2Xcu"
            + "AwMCAwEAAaNFMEMwEgYDVR0TAQH/BAgwBgEB/wIBAjAOBgNVHQ8BAf8EBAMCAQYwHQYDVR0OBBYEFMFDh8m72HoYpeeL6FOrdgKm1+rfMA0GCSqGSIb3DQEB"
            + "CwUAA4IBAQBLevebK2z2BeMSU5rG3JenfHlwukPx/43hRqmostDE5YkJeFZpkAf4Zh8TUaGEDtN8l4rDN+cvAgwu0/6zaPUe8DUaucEhRkiFdGe7Uele738y"
            + "W/y7Ek1PcOqNfTZQbfK3Yd6gYhEzB+OBwVxiV7TLGKGMW+wVm3ozDQ72kIfP/sGwhJoPp2Trw2jWKSNsuc5zWnexD6YQfKQ/rbBeYhUL3Ah+E/KH1jRdVVVJ"
            + "uKxIp23D3cHTJdXwZM9Hx837dfGYo9yTQkqKrAS92Iq2Xd98pReqbRXVsrm4mWLftK34wY+1ZPILA8SBbkd7buMviIO5z3JMps4uoZ0f//f6a0lT";
    static final String LEAF = ""
            + "MIIFwDCCBKigAwIBAgIKEjRWeJCrze8SNDANBgkqhkiG9w0BAQsFADCBwDELMAkGA1UEBhMCREUxITAfBgNVBAcMGE5nxIEgWsO8cmljaCDml6XmnKwg8J+Y"
            + "gDEgMB4GA1UECgwXIExlYWQgInEiLCBhK2I9YzxkPjsjXCAxDjAMBgNVBAsMBSNoYXNoMRowGAYJKoZIhvcNAQkBFgthQGIuZXhhbXBsZTEXMBUGCgmSJomT"
            + "8ixkARkWB2V4YW1wbGUxCzAJBgNVBAUTAjQyMQswCQYEKgMEBQwBeDENMAsGA1UEAwwEbGVhZjAeFw0yMDAxMDIwMzA0MDVaFw00OTEyMzEyMzU5NTlaMDAx"
            + "CzAJBgNVBAYTAk5aMRIwEAYDVQQKDAlEZXRlcm1pbm8xDTALBgNVBAMMBFJvb3QwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAASvIUo7dgbyjEXKIopqduyA"
            + "QfzPvqQjjz0bArD9PbNZle/Z7/3w3nL8u3QvpQmKIbtNLwLSJTjRaxsUO2EmGMcho4IDFDCCAxAwggFVBgNVHREEggFMMIIBSIIJYS5leGFtcGxlgQt1QGIu"
            + "ZXhhbXBsZYYVaHR0cHM6Ly9jLmV4YW1wbGUveD95hwQKAAABhxAgAQ24AAAAAAABAAAAAAABhxAAAAAAAAAAAAAA//8BAgMEhxAAAAAAAAAAAAAAAAAAAAAB"
            + "pIHDMIHAMQswCQYDVQQGEwJERTEhMB8GA1UEBwwYTmfEgSBaw7xyaWNoIOaXpeacrCDwn5iAMSAwHgYDVQQKDBcgTGVhZCAicSIsIGErYj1jPGQ+OyNcIDEO"
            + "MAwGA1UECwwFI2hhc2gxGjAYBgkqhkiG9w0BCQEWC2FAYi5leGFtcGxlMRcwFQYKCZImiZPyLGQBGRYHZXhhbXBsZTELMAkGA1UEBRMCNDIxCzAJBgQqAwQF"
            + "DAF4MQ0wCwYDVQQDDARsZWFmiAkrBgEEAYaNHwGgCgYCKgOgBAwCaGkwFAYDVR0SBA0wC4IJaS5leGFtcGxlMCIGA1UdJQQbMBkGCCsGAQUFBwMBBggrBgEF"
            + "BQcDAgYDKgMEMA4GA1UdDwEB/wQEAwIA+TAJBgNVHRMEAjAAMGEGA1UdHwRaMFgwVqAaoBiGFmh0dHA6Ly9kLmV4YW1wbGUvYy5jcmyBAgZAojSkMjAwMQsw"
            + "CQYDVQQGEwJOWjESMBAGA1UECgwJRGV0ZXJtaW5vMQ0wCwYDVQQDDARSb290MEoGCCsGAQUFBwEBBD4wPDAcBggrBgEFBQcwAYYQaHR0cDovL28uZXhhbXBs"
            + "ZTAcBggrBgEFBQcwAoYQaHR0cDovL3AuZXhhbXBsZTBhBgNVHSAEWjBYME4GBmeBDAECATBEMB8GCCsGAQUFBwIBFhNodHRwczovL2Nwcy5leGFtcGxlMCEG"
            + "CCsGAQUFBwICMBUwDQwDT3JnMAYCAQECAQIMBHRleHQwBgYEKgMECTAOBgUqAwQFBgQFBANhYmMwHwYDVR0jBBgwFoAUwUOHybvYehil54voU6t2AqbX6t8w"
            + "HQYDVR0OBBYEFAIu5yNTsEEm69p2qWJYn0gpkOsTMA0GCSqGSIb3DQEBCwUAA4IBAQB6FhWlJNFBPn7ueqw5TPP1FjFzLzdLyWPYpDaPgwiz4PubM7cWUAOc"
            + "oqoPDHVX2mbEqZVNuRAxaDUDJPuacxfKcw0LyRDFrouRwi4qMHv2pkydzsOHDZIjPDNbiPQlrKVG74+P0akXHbyx0qq0geQQhgIz1hOZtQfXJE+wfri2W8n2"
            + "y5aHQvMowGa2VfX2GyvStpopSg30cZqNHniFPm3q6AUVm1lObWhoumEVLxBV9iWBGI+3+3vI88Ok4NnYTouVkkJZhLaVkxeqesVK/3t81SnddQm8LsFab5p/"
            + "8GU9vQIAzWzBTjujGVQtpqLW6xvKMXc07nYd63z410od2PJw";
    static final String LIST = ""
            + "MIIDDTCCAfUCAQEwDQYJKoZIhvcNAQELBQAwMDELMAkGA1UEBhMCTloxEjAQBgNVBAoMCURldGVybWlubzENMAsGA1UEAwwEUm9vdBcNMjAwMTAyMDMwNDA1"
            + "WhcNNDkxMjMxMjM1OTU5WjCCAV4wQwIKEjRWeJCrze8SNBcNMjAwMTAyMDMwNDA1WjAmMAoGA1UdFQQDCgEBMBgGA1UdGAQRGA8yMDIwMDEwMjAzMDQwNVow"
            + "FAIBBxgPMjA1NTAxMDEwMDAwMDBaMIHsAgEFFw0yMDAxMDIwMzA0MDVaMIHXMIHUBgNVHR0BAf8EgckwgcakgcMwgcAxCzAJBgNVBAYTAkRFMSEwHwYDVQQH"
            + "DBhOZ8SBIFrDvHJpY2gg5pel5pysIPCfmIAxIDAeBgNVBAoMFyBMZWFkICJxIiwgYStiPWM8ZD47I1wgMQ4wDAYDVQQLDAUjaGFzaDEaMBgGCSqGSIb3DQEJ"
            + "ARYLYUBiLmV4YW1wbGUxFzAVBgoJkiaJk/IsZAEZFgdleGFtcGxlMQswCQYDVQQFEwI0MjELMAkGBCoDBAUMAXgxDTALBgNVBAMMBGxlYWYwEgIBBxcNMjAw"
            + "MTAyMDMwNDA1WqAvMC0wCgYDVR0UBAMCAQUwHwYDVR0jBBgwFoAUwUOHybvYehil54voU6t2AqbX6t8wDQYJKoZIhvcNAQELBQADggEBACwdD2rwgI/FpLWn"
            + "R9txjynjgtMKcndRVlkEy/i+IsWS1xbZlHXK9msS576G1DJNrlFIzo42RRgnIQcvnipd3L+tozDaKH2bF8CvofkrbrFTAylsAA70T9EpNtSeiVBfo9gE4tor"
            + "H0fbkDOuJXwsOBHAi1rPXh119PtbY15hf1T6fC0eWRiasCv1kdWidbvJ/rIpnm9/mA7LlXNCpI0tUu0ldbOtY94as0PGcQjNbBhwbcj4C7lM6NLMoNBh/kpx"
            + "KGCXf0fk4r1wcUQcvAF0NwOmnScm5PirPbXiW2T8evNCC2huXvyBPsNSHvznttKdV0CwATnSfAnTGX6/rDu80xg=";
    static InputStream in(String... parts) { return new ByteArrayInputStream(String.join("\n", parts).getBytes()); }

    static String hex(byte[] all) { return all == null ? "null" : new BigInteger(1, all).toString(16); }

    static String block(String name, String text) {
        StringBuilder s = new StringBuilder("-----BEGIN " + name + "-----\n");
        for (int i = 0; i < text.length(); i += 64) s.append(text, i, Math.min(text.length(), i + 64)).append('\n');
        return s + "-----END " + name + "-----";
    }

    interface Act { Object does() throws Exception; }

    static void says(String what, Act act) {
        try {
            System.out.println(what + ": " + act.does());
        } catch (Exception e) {
            System.out.println(what + ": " + e);
        }
    }

    static void shows(X509Certificate c) throws Exception {
        System.out.println(c.getSubjectDN() + " by " + c.getIssuerX500Principal().getName() + " no " + c.getSerialNumber() + " version " + c.getVersion());
        System.out.println("  from " + c.getNotBefore().getTime() + " to " + c.getNotAfter().getTime());
        System.out.println("  " + c.getSigAlgName() + " " + c.getSigAlgOID() + " " + hex(c.getSigAlgParams()) + " " + c.getSignature().length);
        System.out.println("  key " + c.getPublicKey().getAlgorithm() + " " + c.getPublicKey().getFormat() + " " + c.getPublicKey().getEncoded().length);
        System.out.println("  for " + Arrays.toString(c.getKeyUsage()) + " " + c.getExtendedKeyUsage() + " " + c.getBasicConstraints());
        System.out.println("  critical " + new TreeSet<>(c.getCriticalExtensionOIDs() == null ? Set.of() : c.getCriticalExtensionOIDs()) + " " + c.hasUnsupportedCriticalExtension());
        for (boolean isOwn : new boolean[] {true, false}) {
            Collection<List<?>> names = isOwn ? c.getSubjectAlternativeNames() : c.getIssuerAlternativeNames();
            if (names != null) for (List<?> n : names) System.out.println("  " + n.get(0) + " " + (n.get(1) instanceof byte[] ? hex((byte[]) n.get(1)) : n.get(1)));
        }
    }

    public static void main(String[] args) throws Exception {
        CertificateFactory f = CertificateFactory.getInstance("X.509");
        System.out.println(f.getProvider().getName());
        String root = block("CERTIFICATE", ROOT), leaf = block("CERTIFICATE", LEAF);
        X509Certificate first = (X509Certificate) f.generateCertificate(in(root)), second = (X509Certificate) f.generateCertificate(in("some text", leaf));
        shows(first);
        shows(second);
        System.out.println(second);

        first.verify(first.getPublicKey());
        second.verify(first.getPublicKey());
        says("the other way", () -> { first.verify(second.getPublicKey()); return "right"; });
        says("too old", () -> { second.checkValidity(new Date(0)); return "right"; });
        says("as der", () -> f.generateCertificate(new ByteArrayInputStream(first.getEncoded())).equals(first) + " " + first.equals(second));
        says("several", () -> f.generateCertificates(in(root, leaf)).size());
        says("nothing", () -> f.generateCertificate(in("")));
        says("nonsense", () -> f.generateCertificate(in("nonsense")));
        says("cut", () -> f.generateCertificate(new ByteArrayInputStream(first.getEncoded(), 0, 300)));
        says("none", () -> f.generateCertificates(in("")).size());

        X509CRL list = (X509CRL) f.generateCRL(in(block("X509 CRL", LIST)));
        System.out.println(list.getIssuerX500Principal() + " version " + list.getVersion() + " at " + list.getThisUpdate().getTime() + " then " + list.getNextUpdate().getTime());
        list.verify(first.getPublicKey());
        for (X509CRLEntry e : new TreeMap<BigInteger, X509CRLEntry>() {{ for (X509CRLEntry e : list.getRevokedCertificates()) put(e.getSerialNumber(), e); }}.values()) {
            System.out.println("  " + e.getSerialNumber() + " " + e.getRevocationDate().getTime() + " " + e.getRevocationReason());
        }
        System.out.println(list.isRevoked(second) + " " + list.isRevoked(first) + " " + list.getRevokedCertificate(BigInteger.TEN));

        CertPath path = f.generateCertPath(List.of(second, first));
        for (String e : new String[] {"PkiPath", "PKCS7"}) {
            byte[] made = path.getEncoded(e);
            System.out.println(e + " " + made.length + " " + f.generateCertPath(new ByteArrayInputStream(made), e).getCertificates().size());
        }
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("root", first);
        ByteArrayOutputStream to = new ByteArrayOutputStream();
        store.store(to, "password".toCharArray());
        KeyStore again = KeyStore.getInstance("PKCS12");
        again.load(new ByteArrayInputStream(to.toByteArray()), "password".toCharArray());
        for (Enumeration<String> e = again.aliases(); e.hasMoreElements(); ) {
            String n = e.nextElement();
            Certificate c = again.getCertificate(n);
            System.out.println(n + " " + again.isCertificateEntry(n) + " " + c.equals(first) + " " + again.getCertificateAlias(first));
        }
        PKIXParameters p = new PKIXParameters(Set.of(new TrustAnchor(first, null)));
        p.setRevocationEnabled(false);
        p.setDate(new Date(1700000000000L));
        says("path", () -> ((PKIXCertPathValidatorResult) CertPathValidator.getInstance("PKIX").validate(f.generateCertPath(List.of(second)), p)).getTrustAnchor().getTrustedCert().equals(first));
        p.setDate(new Date(5000000000000L));
        says("late path", () -> CertPathValidator.getInstance("PKIX").validate(f.generateCertPath(List.of(second)), p));
    }
}
