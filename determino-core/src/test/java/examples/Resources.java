package examples;

import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.util.Collections;
import java.util.List;

/** Class-path resources read the ways libraries do (Typesafe Config: getResources, then openConnection). */
public class Resources {

    /** Every jar's manifest, the first one read with openStream; a test resource read through a URLConnection. */
    public static String classPath() throws Exception {
        ClassLoader loader = Resources.class.getClassLoader();
        List<URL> manifests = Collections.list(loader.getResources("META-INF/MANIFEST.MF"));
        String first;
        try (InputStream in = manifests.get(0).openStream()) {
            first = new String(in.readAllBytes()).lines().findFirst().orElse("");
        }
        URLConnection c = loader.getResource("determino-pins.properties").openConnection();
        int length;
        try (InputStream in = c.getInputStream()) {
            length = in.readAllBytes().length;
        }
        return (manifests.size() > 1 ? "several manifests" : "one manifest") + ", " + first + ", properties " + (length > 0 ? "read" : "empty");
    }

    /** Reads every manifest there is (Pekko does, for its modules' versions), by the class's loader and the system's. */
    public static String everyManifest() throws Exception {
        String names = "META-INF/MANIFEST.MF";
        List<URL> manifests = Collections.list(Resources.class.getClassLoader().getResources(names));
        int agents = 0;
        for (URL manifest : manifests) {
            try (InputStream in = manifest.openStream()) {
                agents += new String(in.readAllBytes()).contains("HostAgent") ? 1 : 0;
            }
        }
        boolean same = manifests.equals(Collections.list(ClassLoader.getSystemResources(names)));
        return agents + " of determino's agent, " + (same ? "the same" : "others") + " from the system's loader";
    }

    /** Anything off the class path is still unsupported. */
    public static String network() throws Exception {
        try (InputStream in = new URI("https://example.com/").toURL().openStream()) {
            return "read " + in.readAllBytes().length;
        }
    }
}
