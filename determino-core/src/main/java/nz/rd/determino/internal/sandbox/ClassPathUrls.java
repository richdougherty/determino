package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Path;
import java.security.Permission;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import nz.rd.determino.RealIo;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * The connections the JDK's {@code file:} and {@code jar:} URL handlers make on a run's thread, whoever asked: the
 * program, or the JDK's code for it ({@code Class.getResourceAsStream}, an XML parser given a URL's text). A file of the
 * class path ({@link ClassPath}) is read from the host, by determino, which is how the real I/O checks ({@code
 * RealIoGuard}) know it from any other. A {@code file:} URL of anywhere else is the run's disk's ({@link FileUrls}). Any
 * other jar is the host's, left to the checks.
 */
public final class ClassPathUrls {
    private ClassPathUrls() {}

    /** What the JDK's handler is to return for {@code made} (the host agent's hook). */
    public static URLConnection opened(URLConnection made) {
        Ctx c = Engine.current();
        if (c == null || made == null || HostRt.ioIsHidden() || made instanceof OfFile || made instanceof OfJar) {
            return made;
        }
        URL url = made.getURL();
        ClassLoader source = Machine.of(c).program.source;
        try {
            if (made instanceof JarURLConnection jar) {
                Path file = ClassPath.jarOf(url);
                return file != null && ClassPath.holds(source, file) ? new OfJar(jar) : made;
            }
            if (!url.getProtocol().equals("file")) {
                return made;
            }
            Path file = ClassPath.fileOfUrlPath(url.getPath());
            if (file == null) {
                return made;
            }
            return ClassPath.holds(source, file) ? new OfFile(made) : FileUrls.connect(url, file);
        } catch (IOException e) {
            return made;
        }
    }

    /**
     * A {@code URLClassLoader} is about to look in {@code url} (the host agent's hook): the JDK reads the host's disk there.
     * That is for the class path, and for what {@link nz.rd.determino.RealIo} allows; a file the host has besides, or one
     * the run wrote, ends the run. One that neither has is nothing to look in.
     */
    public static void searched(URL url) {
        Ctx c = Engine.current();
        if (c == null || HostRt.ioIsHidden() || !byUrlClassLoader()) {
            return;
        }
        Path file = url.getProtocol().equals("file")
                ? ClassPath.fileOfUrlPath(url.getPath())
                : url.getProtocol().equals("jar") ? ClassPath.jarOf(url) : null;
        Machine m = Machine.of(c);
        if (file == null || m == null || ClassPath.holds(m.program.source, file)) {
            return;
        }
        boolean runs = m.world.disks.has(c, FilesRt.path(file.toString()));
        if (!runs && !file.toFile().exists()) {
            return;
        }
        RealIo policy = m.config.jvm().realIo();
        if (policy.off() || policy.action(RealIo.Kind.FILES, "java.net.URLClassLoader", null) != RealIo.Action.FAIL) {
            return;
        }
        HostRt.realIoFailed("a class loader of the program's looks in " + url + ", "
                + (runs
                        ? "a file of the run's own disk: the JDK reads classes from the host's (not modelled)"
                        : "a file of the host's that isn't on the class path. Put it there, or allow it"
                                + " (RealIo.allow(\"java.net.URLClassLoader\"))"));
    }

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** Not the application's loader, which has the jars of the JVM's agents too. */
    private static boolean byUrlClassLoader() {
        return WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(k -> ClassLoader.class.isAssignableFrom(k))
                .findFirst()
                .map(k -> k == java.net.URLClassLoader.class)
                .orElse(false));
    }

    /** A connection to a file or directory of the class path: the JDK's, called from here. */
    private static final class OfFile extends URLConnection {
        private final URLConnection made;

        OfFile(URLConnection made) {
            super(made.getURL());
            this.made = made;
        }

        @Override
        public void connect() throws IOException {
            made.connect();
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return made.getInputStream();
        }

        @Override
        public String getHeaderField(String name) {
            return made.getHeaderField(name);
        }

        @Override
        public String getHeaderField(int n) {
            return made.getHeaderField(n);
        }

        @Override
        public String getHeaderFieldKey(int n) {
            return made.getHeaderFieldKey(n);
        }

        @Override
        public Map<String, List<String>> getHeaderFields() {
            return made.getHeaderFields();
        }

        @Override
        public long getContentLengthLong() {
            return made.getContentLengthLong();
        }

        @Override
        public long getLastModified() {
            return made.getLastModified();
        }

        @Override
        @SuppressWarnings("removal")
        public Permission getPermission() throws IOException {
            return made.getPermission();
        }

        @Override
        public void setUseCaches(boolean use) {
            made.setUseCaches(use);
        }

        @Override
        public boolean getUseCaches() {
            return made.getUseCaches();
        }

        @Override
        public String toString() {
            return made.toString();
        }
    }

    /** A connection to a jar of the class path or an entry of one: the JDK's, called from here. */
    private static final class OfJar extends JarURLConnection {
        private final JarURLConnection made;

        OfJar(JarURLConnection made) throws IOException {
            super(made.getURL());
            this.made = made;
        }

        @Override
        public void connect() throws IOException {
            made.connect();
        }

        @Override
        public JarFile getJarFile() throws IOException {
            return made.getJarFile();
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return made.getInputStream();
        }

        @Override
        public String getHeaderField(String name) {
            return made.getHeaderField(name);
        }

        @Override
        public String getHeaderField(int n) {
            return made.getHeaderField(n);
        }

        @Override
        public String getHeaderFieldKey(int n) {
            return made.getHeaderFieldKey(n);
        }

        @Override
        public Map<String, List<String>> getHeaderFields() {
            return made.getHeaderFields();
        }

        @Override
        public String getContentType() {
            return made.getContentType();
        }

        @Override
        public long getContentLengthLong() {
            return made.getContentLengthLong();
        }

        @Override
        public long getLastModified() {
            return made.getLastModified();
        }

        @Override
        @SuppressWarnings("removal")
        public Permission getPermission() throws IOException {
            return made.getPermission();
        }

        @Override
        public void setUseCaches(boolean use) {
            made.setUseCaches(use);
        }

        @Override
        public boolean getUseCaches() {
            return made.getUseCaches();
        }

        @Override
        public String toString() {
            return made.toString();
        }
    }
}
