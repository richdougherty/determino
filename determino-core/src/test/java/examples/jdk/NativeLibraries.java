package examples.jdk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Native libraries that a program would like to have. */
public final class NativeLibraries {
    private NativeLibraries() {}

    /** As Tomcat looks for its own, and does without. */
    public static String missing() {
        String said = "";
        try {
            System.load("/opt/tomcat/bin/libtcnative-2.so");
        } catch (UnsatisfiedLinkError e) {
            said = e.getMessage();
        }
        try {
            System.loadLibrary("tcnative-2");
        } catch (UnsatisfiedLinkError e) {
            said += "; " + e.getMessage();
        }
        try {
            Runtime.getRuntime().loadLibrary("tcnative-2");
        } catch (UnsatisfiedLinkError e) {
            said += "; " + e.getMessage();
        }
        return said;
    }

    /** As jars with native code in them do. */
    public static String unpacked() throws Exception {
        Path lib = Files.createTempFile("lib", ".so");
        Files.write(lib, new byte[] {1, 2, 3});
        System.load(lib.toString());
        return "loaded";
    }

    /** A class whose loader says where its libraries are. */
    public static String foundByItsLoader() throws Exception {
        Object said = new Finds().loadClass("examples.jdk.NativeLibraries$Asks").getMethod("ask").invoke(null);
        return (String) said;
    }

    /** Asks for a library, and does without. */
    public static final class Asks {
        private Asks() {}

        public static String ask() {
            try {
                System.loadLibrary("x");
                return "loaded";
            } catch (UnsatisfiedLinkError e) {
                return "missing";
            }
        }
    }

    private static final class Finds extends ClassLoader {
        @Override
        protected String findLibrary(String name) {
            return "/opt/lib" + name + ".so";
        }

        @Override
        public Class<?> loadClass(String name) throws ClassNotFoundException {
            if (!name.endsWith("$Asks")) {
                return super.loadClass(name);
            }
            try (InputStream in = getResourceAsStream(name.replace('.', '/') + ".class")) {
                byte[] b = in.readAllBytes();
                return defineClass(name, b, 0, b.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }
}
