package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.ProviderMismatchException;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A run's default {@code java.nio.file} file system on a host whose own isn't POSIX's (Windows): POSIX paths, as
 * {@code sun.nio.fs.UnixPath} has them, which {@code FileSystems.getDefault()} returns on a run's thread there
 * (the host agent's {@code PosixPaths}). On Linux and macOS a run has the JDK's own, which is POSIX already.
 *
 * <p>Paths only. The program's {@code java.nio.file.Files} calls go to the run's files already ({@link FilesRt},
 * by the path's text); what reaches this provider's I/O is the JDK's own code outside the run, which on Linux would
 * reach a native the real I/O guard stops. Here it is stopped the same way ({@code realIo}). Where the guard lets it be (javac
 * looking for its class path, a scenario that allows it), a read finds nothing, as on a Linux host without that file: a POSIX
 * path names no Windows file. Anything else is refused.
 */
public final class RunFileSystem extends FileSystem {
    private static final RunFileSystem INSTANCE = new RunFileSystem();

    /** The one run file system: its paths name a run's files whichever run's thread uses them. */
    public static FileSystem get() {
        return INSTANCE;
    }

    /** The host's default file system, for host paths a run's thread meets (the JDK's own, on the class path). */
    private static volatile FileSystem host;

    /** Called off a run's thread, before any run, by the host agent. */
    public static void hostIs(FileSystem fs) {
        host = fs;
    }

    /** A file URL's path to a drive ({@code /C:/x}) as the host's file system takes it ({@code C:/x}). */
    private static String hostForm(String p) {
        return p.length() >= 3 && p.charAt(0) == '/' && p.charAt(2) == ':' ? p.substring(1) : p;
    }

    private static boolean hostPath(String p) {
        return host != null && nz.rd.determino.internal.hostbridge.HostBridge.hostPath(p);
    }

    /** Whether {@code fs} is the host's default file system, on a host whose paths aren't a run's (Windows). */
    static boolean isHosts(FileSystem fs) {
        return host != null && fs == host;
    }

    /**
     * A path of the run's for {@code path}, which may be the host's. On Windows the class path's files are where their URLs
     * say: {@code C:\classes\a.txt} is {@code /C:/classes/a.txt} on the run's disk, and nothing else of the host's is there.
     */
    static String runPath(String path) {
        if (!hostPath(path)) {
            return path;
        }
        String p = path.replace('\\', '/');
        return p.length() >= 2 && p.charAt(1) == ':' ? "/" + p : p;
    }

    /** The host's file that {@code path}, a run's, stands for if it is of the class path; null if it can't be one. */
    static Path hostFile(String path) {
        if (host == null) {
            return Path.of(path);
        }
        if (path.length() == 3 && hostPath(path)) {
            return host.getPath(hostForm(path) + "/"); // The drive's root: C: alone is where the JVM is on it.
        }
        return hostPath(path) ? host.getPath(hostForm(path)) : null;
    }

    private final Provider provider = new Provider();
    private final RunPath root = new RunPath(this, "/");

    private RunFileSystem() {}

    @Override
    public FileSystemProvider provider() {
        return provider;
    }

    @Override
    public void close() {
        throw new UnsupportedOperationException("the default file system can't be closed");
    }

    @Override
    public boolean isOpen() {
        return true;
    }

    @Override
    public boolean isReadOnly() {
        return false;
    }

    @Override
    public String getSeparator() {
        return "/";
    }

    @Override
    public Iterable<Path> getRootDirectories() {
        return List.of(root);
    }

    @Override
    public Iterable<FileStore> getFileStores() {
        refuse("FileSystem.getFileStores");
        return List.of();
    }

    /** As Linux's default file system says. */
    @Override
    public Set<String> supportedFileAttributeViews() {
        return Set.of("basic", "posix", "unix", "owner", "dos", "user");
    }

    @Override
    public Path getPath(String first, String... more) {
        if (more.length == 0 && first.length() >= 3 && first.charAt(0) == '/' && first.charAt(2) == ':') {
            // A file URL's path to a drive (/C:/x): the run's own rules take its ".." first, so a path that climbs
            // out of the drive (/C:/a/../../etc) is the run's (/etc), as climbing out of a class path is on Linux.
            first = nz.rd.determino.internal.hostbridge.HostBridge.posix_canonicalize(first);
        }
        if (hostPath(first)) {
            return host.getPath(hostForm(first), more);
        }
        StringBuilder sb = new StringBuilder(first);
        for (String m : more) {
            if (!m.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append('/');
                }
                sb.append(m);
            }
        }
        return new RunPath(this, check(sb.toString()));
    }

    private static String check(String path) {
        int nul = path.indexOf('\u0000');
        if (nul >= 0) {
            throw new InvalidPathException(path, "Nul character not allowed", nul);
        }
        return path;
    }

    @Override
    public PathMatcher getPathMatcher(String syntaxAndPattern) {
        int colon = syntaxAndPattern.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException(syntaxAndPattern);
        }
        String syntax = syntaxAndPattern.substring(0, colon);
        String input = syntaxAndPattern.substring(colon + 1);
        Pattern p;
        if (syntax.equalsIgnoreCase("glob")) {
            p = Pattern.compile(globToRegex(input));
        } else if (syntax.equalsIgnoreCase("regex")) {
            p = Pattern.compile(input);
        } else {
            throw new UnsupportedOperationException("Syntax '" + syntax + "' not recognized");
        }
        return path -> p.matcher(path.toString()).matches();
    }

    /** A POSIX glob as a regex: * and ? within a name, ** across them, [...] ([!...] negated), {a,b}, \ escapes. */
    static String globToRegex(String glob) {
        StringBuilder re = new StringBuilder("^");
        boolean inGroup = false;
        int i = 0;
        while (i < glob.length()) {
            char c = glob.charAt(i++);
            switch (c) {
                case '\\' -> {
                    if (i == glob.length()) {
                        throw new java.util.regex.PatternSyntaxException("No character to escape", glob, i - 1);
                    }
                    quote(re, glob.charAt(i++));
                }
                case '/' -> re.append('/');
                case '[' -> {
                    re.append("[[^/]&&[");
                    if (i < glob.length() && glob.charAt(i) == '^') {
                        re.append("\\^");
                        i++;
                    } else if (i < glob.length() && glob.charAt(i) == '!') {
                        re.append('^');
                        i++;
                    }
                    boolean closed = false;
                    while (i < glob.length()) {
                        c = glob.charAt(i++);
                        if (c == ']') {
                            closed = true;
                            break;
                        }
                        if (c == '/') {
                            throw new java.util.regex.PatternSyntaxException(
                                    "Explicit 'name separator' in class", glob, i - 1);
                        }
                        if (c == '\\' || c == '[' || c == '&' && i < glob.length() && glob.charAt(i) == '&') {
                            re.append('\\');
                        }
                        re.append(c);
                    }
                    if (!closed) {
                        throw new java.util.regex.PatternSyntaxException("Missing ']'", glob, i - 1);
                    }
                    re.append("]]");
                }
                case '{' -> {
                    if (inGroup) {
                        throw new java.util.regex.PatternSyntaxException("Cannot nest groups", glob, i - 1);
                    }
                    re.append("(?:(?:");
                    inGroup = true;
                }
                case '}' -> {
                    if (inGroup) {
                        re.append("))");
                        inGroup = false;
                    } else {
                        re.append('}');
                    }
                }
                case ',' -> re.append(inGroup ? ")|(?:" : ",");
                case '*' -> {
                    if (i < glob.length() && glob.charAt(i) == '*') {
                        re.append(".*");
                        i++;
                    } else {
                        re.append("[^/]*");
                    }
                }
                case '?' -> re.append("[^/]");
                default -> quote(re, c);
            }
        }
        if (inGroup) {
            throw new java.util.regex.PatternSyntaxException("Missing '}'", glob, glob.length() - 1);
        }
        return re.append('$').toString();
    }

    private static void quote(StringBuilder re, char c) {
        if ("\\^$.|?*+()[]{}".indexOf(c) >= 0) {
            re.append('\\');
        }
        re.append(c);
    }

    @Override
    public UserPrincipalLookupService getUserPrincipalLookupService() {
        refuse("FileSystem.getUserPrincipalLookupService");
        throw new UnsupportedOperationException("a run's users (not modelled)");
    }

    @Override
    public WatchService newWatchService() throws IOException {
        refuse("FileSystem.newWatchService");
        throw new UnsupportedOperationException("a watch service on a run's files (not modelled)");
    }

    /**
     * The JDK's own code reaching a run's files by this provider: the real I/O guard decides, as for the native
     * Linux would reach. If it lets the call through, there is still nothing to do it with.
     */
    static void refuse(String what) {
        nz.rd.determino.internal.host.RealIoGuard.check(
                "FILES", "RunFileSystem: " + what); // Off a run's threads, nothing.
    }

    private static NoSuchFileException noneHere(String what, Path path) {
        refuse(what);
        return new NoSuchFileException(path.toString());
    }

    private static UnsupportedOperationException notHere(String what) {
        refuse(what);
        return new UnsupportedOperationException(
                what + " on a run's file outside the run's own calls: not modelled on this host (Windows)");
    }

    /**
     * The JDK class a run's object of {@code c} stands in for, as the run's JDK calls judge it ({@code
     * JdkCallsRt}): a {@link RunPath} is the {@code sun.nio.fs.UnixPath} a run has on Linux and macOS, so a call on it
     * takes the steps a call on that does, on every host. Null for any other class. (The file system and its provider
     * are judged as {@code java.nio.file}'s abstract classes, which the JDK's table treats as Linux's and macOS's own.)
     */
    static String standsFor(Class<?> c) {
        return c == RunPath.class ? UNIX_PATH : null;
    }

    static final String UNIX_PATH = "sun.nio.fs.UnixPath";

    /** A POSIX path: its text normalised as UnixPath's is (no doubled slashes, no trailing one but the root's). */
    static final class RunPath implements Path {
        private final RunFileSystem fs;
        private final String path;
        private String[] names;

        RunPath(RunFileSystem fs, String given) {
            this.fs = fs;
            this.path = nz.rd.determino.internal.hostbridge.HostBridge.posix_normalize(given);
        }

        private String[] names() {
            if (names == null) {
                names = path.isEmpty()
                        ? new String[] {""}
                        : Arrays.stream(path.split("/"))
                                .filter(s -> !s.isEmpty())
                                .toArray(String[]::new);
            }
            return names;
        }

        private static RunPath of(Path p) {
            if (p instanceof RunPath r) {
                return r;
            }
            if (p == null) {
                throw new NullPointerException();
            }
            throw new ProviderMismatchException();
        }

        private RunPath relative(int from, int to) {
            return new RunPath(fs, String.join("/", Arrays.copyOfRange(names(), from, to)));
        }

        @Override
        public FileSystem getFileSystem() {
            return fs;
        }

        @Override
        public boolean isAbsolute() {
            return path.startsWith("/");
        }

        @Override
        public Path getRoot() {
            return isAbsolute() ? fs.root : null;
        }

        @Override
        public Path getFileName() {
            if (path.isEmpty()) {
                return this;
            }
            String[] n = names();
            if (n.length == 0) {
                return null;
            }
            return n.length == 1 && !isAbsolute() ? this : new RunPath(fs, n[n.length - 1]);
        }

        @Override
        public Path getParent() {
            String[] n = names();
            if (n.length == 0 || path.isEmpty()) {
                return null;
            }
            if (n.length == 1) {
                return isAbsolute() ? fs.root : null;
            }
            String parent = String.join("/", Arrays.copyOf(n, n.length - 1));
            return new RunPath(fs, isAbsolute() ? "/" + parent : parent);
        }

        @Override
        public int getNameCount() {
            return names().length;
        }

        @Override
        public Path getName(int index) {
            String[] n = names();
            if (index < 0 || index >= n.length) {
                throw new IllegalArgumentException();
            }
            return new RunPath(fs, n[index]);
        }

        @Override
        public Path subpath(int beginIndex, int endIndex) {
            if (beginIndex < 0 || beginIndex >= names().length || endIndex > names().length || beginIndex >= endIndex) {
                throw new IllegalArgumentException();
            }
            return relative(beginIndex, endIndex);
        }

        @Override
        public boolean startsWith(Path other) {
            if (!(java.util.Objects.requireNonNull(other) instanceof RunPath o)) {
                return false;
            }
            if (o.isAbsolute() != isAbsolute()) {
                return false;
            }
            if (o.path.isEmpty()) {
                return path.isEmpty();
            }
            String[] a = names();
            String[] b = o.names();
            if (b.length > a.length) {
                return false;
            }
            for (int i = 0; i < b.length; i++) {
                if (!a[i].equals(b[i])) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public boolean endsWith(Path other) {
            if (!(java.util.Objects.requireNonNull(other) instanceof RunPath o)) {
                return false;
            }
            if (o.isAbsolute()) {
                return equals(o);
            }
            if (o.path.isEmpty()) {
                return path.isEmpty();
            }
            String[] a = names();
            String[] b = o.names();
            if (b.length > a.length) {
                return false;
            }
            for (int i = 0; i < b.length; i++) {
                if (!a[a.length - b.length + i].equals(b[i])) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public Path normalize() {
            List<String> out = new ArrayList<>();
            for (String n : names()) {
                if (n.equals(".") || n.isEmpty()) {
                    continue;
                }
                if (n.equals("..")) {
                    if (!out.isEmpty() && !out.get(out.size() - 1).equals("..")) {
                        out.remove(out.size() - 1);
                        continue;
                    }
                    if (isAbsolute()) {
                        continue; // above the root is the root
                    }
                }
                out.add(n);
            }
            String joined = String.join("/", out);
            return new RunPath(fs, isAbsolute() ? "/" + joined : joined);
        }

        @Override
        public Path resolve(Path other) {
            RunPath o = of(other);
            if (o.isAbsolute()) {
                return o;
            }
            if (o.path.isEmpty()) {
                return this;
            }
            if (path.isEmpty()) {
                return o;
            }
            return new RunPath(fs, path + "/" + o.path);
        }

        @Override
        public Path relativize(Path other) {
            RunPath o = of(other);
            if (o.isAbsolute() != isAbsolute()) {
                throw new IllegalArgumentException("'other' is different type of Path");
            }
            if (equals(o)) {
                return new RunPath(fs, "");
            }
            if (path.isEmpty()) {
                return o;
            }
            String[] a = names();
            String[] b = o.path.isEmpty() ? new String[0] : o.names();
            int common = 0;
            while (common < a.length && common < b.length && a[common].equals(b[common])) {
                common++;
            }
            List<String> out = new ArrayList<>();
            for (int i = common; i < a.length; i++) {
                out.add("..");
            }
            out.addAll(Arrays.asList(b).subList(common, b.length));
            return new RunPath(fs, String.join("/", out));
        }

        @Override
        public URI toUri() {
            String abs = ((RunPath) toAbsolutePath()).path;
            try {
                return FilesRt.uri(new URI("file", null, abs.startsWith("//") ? "//" + abs : abs, null));
            } catch (URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public Path toAbsolutePath() {
            return isAbsolute() ? this : new RunPath(fs, SystemRt.propertyNow("user.dir", "/")).resolve(this);
        }

        /** A run's disk has no links: the absolute path, normalised. */
        @Override
        public Path toRealPath(LinkOption... options) {
            return toAbsolutePath().normalize();
        }

        @Override
        public java.io.File toFile() {
            return new java.io.File(path);
        }

        @Override
        public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) {
            refuse("Path.register");
            throw new UnsupportedOperationException("a watch service on a run's files (not modelled)");
        }

        @Override
        public int compareTo(Path other) {
            return path.compareTo(of(other).path);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof RunPath r && r.path.equals(path);
        }

        @Override
        public int hashCode() {
            return path.hashCode();
        }

        @Override
        public String toString() {
            return path;
        }
    }

    /** The provider of the run's paths: their URIs, and refusals for I/O the run's own calls don't make. */
    final class Provider extends FileSystemProvider {
        @Override
        public String getScheme() {
            return "file";
        }

        @Override
        public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
            throw new java.nio.file.FileSystemAlreadyExistsException();
        }

        @Override
        public FileSystem getFileSystem(URI uri) {
            checkUri(uri);
            return RunFileSystem.this;
        }

        @Override
        public Path getPath(URI uri) {
            checkUri(uri);
            String p = uri.getPath();
            if (p == null || p.isEmpty()) {
                throw new IllegalArgumentException("URI path component is empty");
            }
            return RunFileSystem.this.getPath(check(p)); // a drive's (/C:/x) as getPath takes it: climbs first
        }

        private void checkUri(URI uri) {
            if (!uri.isAbsolute() || !"file".equalsIgnoreCase(uri.getScheme())) {
                throw new IllegalArgumentException("URI scheme is not \"file\"");
            }
            if (uri.getRawAuthority() != null) {
                throw new IllegalArgumentException("URI has an authority component");
            }
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("URI has a query or fragment component");
            }
        }

        @Override
        public SeekableByteChannel newByteChannel(
                Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException {
            if (options.contains(StandardOpenOption.WRITE) || options.contains(StandardOpenOption.APPEND)) {
                throw notHere("newByteChannel");
            }
            throw noneHere("newByteChannel", path);
        }

        @Override
        public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter)
                throws IOException {
            throw noneHere("newDirectoryStream", dir);
        }

        @Override
        public void createDirectory(Path dir, FileAttribute<?>... attrs) {
            throw notHere("createDirectory");
        }

        @Override
        public void delete(Path path) {
            throw notHere("delete");
        }

        @Override
        public void copy(Path source, Path target, CopyOption... options) {
            throw notHere("copy");
        }

        @Override
        public void move(Path source, Path target, CopyOption... options) {
            throw notHere("move");
        }

        /** No links on a run's disk: the same file is the same absolute, normalised path. */
        @Override
        public boolean isSameFile(Path path, Path path2) {
            return path.equals(path2)
                    || path.toAbsolutePath()
                            .normalize()
                            .equals(path2.toAbsolutePath().normalize());
        }

        /** As on Linux: a name that starts with a dot. */
        @Override
        public boolean isHidden(Path path) {
            Path name = path.getFileName();
            return name != null && name.toString().startsWith(".");
        }

        @Override
        public FileStore getFileStore(Path path) {
            throw notHere("getFileStore");
        }

        @Override
        public void checkAccess(Path path, AccessMode... modes) throws IOException {
            throw noneHere("checkAccess", path);
        }

        @Override
        public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
            throw notHere("getFileAttributeView");
        }

        @Override
        public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options)
                throws IOException {
            throw noneHere("readAttributes", path);
        }

        @Override
        public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options)
                throws IOException {
            throw noneHere("readAttributes", path);
        }

        @Override
        public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
            throw notHere("setAttribute");
        }
    }
}
