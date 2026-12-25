package nz.rd.determino.guest;

import java.net.URI;
import java.net.URL;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** The files that come with the program's classes, by the file: URLs that a class loader hands over, and where the classes are from. */
final class ProgramFiles {
    private ProgramFiles() {}

    private static final ConcurrentHashMap<String, ProtectionDomain> DOMAINS = new ConcurrentHashMap<>();

    /** That of the classes in this directory: one for all of them, as in a JVM. */
    static ProtectionDomain domain(String directory) throws Exception {
        ProtectionDomain domain = DOMAINS.get(directory);
        if (domain == null) {
            CodeSource source = new CodeSource(new URI("file", null, directory, null).toURL(), (CodeSigner[]) null);
            DOMAINS.putIfAbsent(directory, new ProtectionDomain(source, null, ClassLoader.getSystemClassLoader(), null));
            domain = DOMAINS.get(directory);
        }
        return domain;
    }

    /** The first file of these. */
    static URL first(String[] paths) throws Exception {
        return new URI("file", null, paths[0], null).toURL();
    }

    static Enumeration<URL> all(String[] paths) throws Exception {
        List<URL> all = new ArrayList<>();
        for (String path : paths) {
            all.add(new URI("file", null, path, null).toURL());
        }
        return Collections.enumeration(all);
    }
}
