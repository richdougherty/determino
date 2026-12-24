package examples.jdk;

import java.lang.module.Configuration;
import java.lang.module.ModuleFinder;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.Security;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;
import java.util.ServiceLoader;
import java.util.Set;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** What a program asks the JDK for that the JDK reads from its own installation. */
public final class PartsOfTheJdk {
    private PartsOfTheJdk() {}

    public static String modules() {
        return "" + (ModuleFinder.ofSystem().findAll().size() > 10);
    }

    public static String modulesByReflection() throws Exception {
        Object finder = ModuleFinder.class.getMethod("ofSystem").invoke(null);
        return "" + ((ModuleFinder) finder).find("java.base").isPresent();
    }

    public static String moduleContents() throws Exception {
        try (var reader = ModuleFinder.ofSystem().find("java.base").get().open()) {
            return "" + (reader.read("java/lang/Object.class").get().remaining() > 100);
        }
    }

    public static String configuration() {
        return ""
                + Configuration.empty()
                        .resolve(ModuleFinder.ofSystem(), ModuleFinder.of(), Set.of("java.logging"))
                        .findModule("java.logging")
                        .isPresent();
    }

    public static String tls() throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        return "" + (context.getSocketFactory() != null);
    }

    public static String defaultTls() throws Exception {
        return "" + (SSLContext.getDefault().getSocketFactory() != null);
    }

    public static String httpClient() {
        return "" + (HttpClient.newHttpClient().sslContext() != null);
    }

    public static String trustedIssuers() throws Exception {
        return "" + (issuers() > 10);
    }

    /** A trust store of the program's, by the property, isn't looked for on the host. */
    public static String trustStoreNamedByTheProgram(String host) throws Exception {
        System.setProperty("javax.net.ssl.trustStore", host);
        return "" + (issuers() != 0);
    }

    /** Names an empty store that it wrote itself: a JVM then trusts nobody. */
    public static String trustStoreOfTheProgram() throws Exception {
        KeyStore empty = KeyStore.getInstance("PKCS12");
        empty.load(null, null);
        Path store = Files.createTempFile("empty", ".p12");
        try (var out = Files.newOutputStream(store)) {
            empty.store(out, new char[0]);
        }
        String before = System.getProperty("javax.net.ssl.trustStore");
        System.setProperty("javax.net.ssl.trustStore", store.toString());
        try {
            return issuers() == 0 ? "the program's" : "the JDK's";
        } finally {
            if (before == null) {
                System.clearProperty("javax.net.ssl.trustStore");
            } else {
                System.setProperty("javax.net.ssl.trustStore", before);
            }
            Files.delete(store);
        }
    }

    private static int issuers() throws Exception {
        TrustManagerFactory factory = TrustManagerFactory.getInstance("PKIX");
        factory.init((KeyStore) null);
        return ((X509TrustManager) factory.getTrustManagers()[0]).getAcceptedIssuers().length;
    }

    public static String providers() {
        return "" + (Security.getProviders().length > 5);
    }

    public static String zones() {
        return "" + (ZoneId.getAvailableZoneIds().size() > 100);
    }

    public static String currencies() {
        return "" + (Currency.getAvailableCurrencies().size() > 100
                && Currency.getInstance(Locale.JAPAN).getCurrencyCode().equals("JPY"));
    }

    public static String services() {
        return "" + ServiceLoader.load(java.nio.file.spi.FileSystemProvider.class).iterator().hasNext();
    }

    public static String classFile() throws Exception {
        return "" + (Files.size(Path.of(java.net.URI.create("jrt:/java.base/java/lang/Object.class"))) > 100);
    }

    public static String xml() throws Exception {
        javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder();
        return "" + (javax.xml.transform.TransformerFactory.newInstance().newTransformer() != null);
    }
}
