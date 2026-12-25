package nz.rd.determino.internal.sandbox;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.engine.Op;

/**
 * What the guest's files reach: the calling node's host's disk ({@link Disks}). The stand-in streams
 * ({@code determino.replace.java.io}) call the stream hooks; {@code java.io.File}'s and
 * {@code java.nio.file.Files}' file-system methods are rewritten to the others. Paths are absolute.
 */
public final class FilesRt {
    private FilesRt() {}

    private static Ctx ctx() {
        Ctx c = Engine.current();
        if (c == null) {
            throw new IllegalStateException(
                    "a file used on thread \"" + Thread.currentThread().getName() + "\", which no run controls");
        }
        return c;
    }

    private static Disks disks(Ctx c) {
        return Machine.of(c).world.disks;
    }

    /** Absolute and normalised: a relative path is against the node's {@code user.dir}, not the host JVM's. */
    public static String path(String given) {
        String p = RunFileSystem.runPath(given).replace('\\', '/');
        return Disks.norm(p.startsWith("/") ? p : SystemRt.propertyNow("user.dir", "/") + "/" + p);
    }

    private static String path(File f) {
        return path(f.getPath());
    }

    private static String path(Path p) {
        if (foreign(p)) {
            Rt.unsupported("a file moved between " + p.getFileSystem() + " and the run's own disk (not modelled)");
        }
        return path(p.toString());
    }

    /**
     * Whether {@code p} is on a file system that isn't the default one, and so not on the run's disk: a jar's, the JDK's
     * own ({@code jrt:/}), or one of the program's (Jimfs). What the program asks of it is that one's to answer. A path of
     * the host's own, on Windows, names a file of the run's disk ({@link RunFileSystem#runPath}).
     */
    private static boolean foreign(Path p) {
        return p != null
                && p.getFileSystem() != java.nio.file.FileSystems.getDefault()
                && !RunFileSystem.isHosts(p.getFileSystem());
    }

    // ---- java.nio.file.FileSystems: a jar of the class path, as a file system ----

    /**
     * The jars a run has open as file systems by their URIs, which the JDK keeps for the whole JVM: its other runs'
     * would be there. Closed once the run is gone, if the run didn't.
     */
    static final class JarSystems {
        private static final java.lang.ref.Cleaner CLEANER = java.lang.ref.Cleaner.create();

        private final java.util.Map<String, java.nio.file.FileSystem> byUri = new java.util.HashMap<>();
        private final List<java.nio.file.FileSystem> all = new java.util.concurrent.CopyOnWriteArrayList<>();

        JarSystems() {
            List<java.nio.file.FileSystem> opened = all;
            CLEANER.register(this, () -> {
                for (java.nio.file.FileSystem fs : opened) {
                    try {
                        fs.close(); // Read-only: it has nothing to write.
                    } catch (IOException e) {
                        // Nothing more to do for it.
                    }
                }
            });
        }
    }

    @InsteadOf("java.nio.file.FileSystems.newFileSystem")
    public static java.nio.file.FileSystem fileSystems_newFileSystem(java.net.URI uri, java.util.Map<String, ?> env)
            throws IOException {
        return fileSystems_newFileSystem(uri, env, null);
    }

    @InsteadOf("java.nio.file.FileSystems.newFileSystem")
    public static java.nio.file.FileSystem fileSystems_newFileSystem(
            java.net.URI uri, java.util.Map<String, ?> env, ClassLoader loader) throws IOException {
        if (!"jar".equalsIgnoreCase(uri.getScheme())) {
            return java.nio.file.FileSystems.newFileSystem(uri, env, loader);
        }
        String jar = jarOf(uri);
        Ctx c = ctx();
        Machine machine = Machine.of(c);
        JarSystems systems = machine.jarSystems;
        machine.share(c, Op.change("open a jar as a file system", "the jars open as file systems"));
        machine.monitors.jdkEnter(c, systems); // The JDK's provider holds a lock while it opens one, which takes steps here.
        try {
            java.nio.file.FileSystem open = systems.byUri.get(jar);
            if (open != null && open.isOpen()) {
                throw new java.nio.file.FileSystemAlreadyExistsException(jar);
            }
            java.nio.file.FileSystem fs = fileSystems_newFileSystem(Path.of(jar), env, loader);
            systems.byUri.put(jar, fs);
            return fs;
        } finally {
            machine.monitors.jdkExit(c, systems);
        }
    }

    @InsteadOf("java.nio.file.FileSystems.getFileSystem")
    public static java.nio.file.FileSystem fileSystems_getFileSystem(java.net.URI uri) {
        if (!"jar".equalsIgnoreCase(uri.getScheme())) {
            return java.nio.file.FileSystems.getFileSystem(uri);
        }
        String jar = jarOf(uri);
        Ctx c = ctx();
        Machine machine = Machine.of(c);
        JarSystems systems = machine.jarSystems;
        machine.share(c, Op.use("look for a jar's file system", "the jars open as file systems"));
        machine.monitors.jdkEnter(c, systems);
        try {
            java.nio.file.FileSystem open = systems.byUri.get(jar);
            if (open == null || !open.isOpen()) {
                throw new java.nio.file.FileSystemNotFoundException();
            }
            return open;
        } finally {
            machine.monitors.jdkExit(c, systems);
        }
    }

    /** The jar's path in {@code jar:file:/the/jar!/an/entry}. */
    private static String jarOf(java.net.URI uri) {
        String file = uri.getRawSchemeSpecificPart();
        int entry = file.indexOf("!/");
        try {
            return path(Path.of(java.net.URI.create(entry < 0 ? file : file.substring(0, entry))));
        } catch (java.nio.file.FileSystemNotFoundException e) {
            throw new IllegalArgumentException(e.getMessage(), e); // Not a file's.
        }
    }

    @InsteadOf("java.nio.file.FileSystems.newFileSystem")
    public static java.nio.file.FileSystem fileSystems_newFileSystem(Path jar) throws IOException {
        return fileSystems_newFileSystem(jar, java.util.Map.of(), null);
    }

    @InsteadOf("java.nio.file.FileSystems.newFileSystem")
    public static java.nio.file.FileSystem fileSystems_newFileSystem(Path jar, ClassLoader loader) throws IOException {
        return fileSystems_newFileSystem(jar, java.util.Map.of(), loader);
    }

    @InsteadOf("java.nio.file.FileSystems.newFileSystem")
    public static java.nio.file.FileSystem fileSystems_newFileSystem(Path jar, java.util.Map<String, ?> env)
            throws IOException {
        return fileSystems_newFileSystem(jar, env, null);
    }

    /** Read-only, whatever the program asks: the jar is the host's own. */
    @InsteadOf("java.nio.file.FileSystems.newFileSystem")
    public static java.nio.file.FileSystem fileSystems_newFileSystem(
            Path jar, java.util.Map<String, ?> env, ClassLoader loader) throws IOException {
        if (foreign(jar)) {
            return java.nio.file.FileSystems.newFileSystem(jar, env, loader);
        }
        try {
            openingJar(jar, "FileSystems.newFileSystem");
        } catch (java.nio.file.NoSuchFileException e) {
            if ("true".equals(String.valueOf(env.get("create")))
                    && file_exists(new File(path(jar)).getAbsoluteFile().getParentFile())) {
                Rt.unsupported(
                        "FileSystems.newFileSystem of " + jar + " with create=true: the JDK would make the zip on the"
                                + " host's disk (not modelled). java.util.zip.ZipOutputStream makes one on the run's own");
            }
            throw e;
        }
        java.nio.file.FileSystem fs;
        try {
            fs = java.nio.file.FileSystems.newFileSystem(Path.of(path(jar)), env, loader);
        } finally {
            openedJar();
        }
        try {
            java.lang.reflect.Field readOnly = fs.getClass().getDeclaredField("readOnly"); // Opened by HostAgent.
            readOnly.setAccessible(true);
            readOnly.setBoolean(fs, true);
        } catch (ReflectiveOperationException | RuntimeException e) {
            fs.close();
            Rt.unsupported("FileSystems.newFileSystem of " + jar + ", which can't be made read-only here: " + e);
        }
        Machine.of(ctx()).jarSystems.all.add(fs);
        return fs;
    }

    /** Per class of files, the methods of File's it has of its own: as {@code name(ParameterTypes)}. */
    private static final ClassValue<java.util.Set<String>> OVERRIDDEN = new ClassValue<>() {
        @Override
        protected java.util.Set<String> computeValue(Class<?> c) {
            java.util.Set<String> own = new java.util.HashSet<>();
            for (java.lang.reflect.Method m : c.getMethods()) {
                if (m.getDeclaringClass() != File.class) {
                    own.add(m.getName()
                            + java.util.Arrays.stream(m.getParameterTypes())
                                    .map(Class::getSimpleName)
                                    .collect(java.util.stream.Collectors.joining(",", "(", ")")));
                }
            }
            return own;
        }
    };

    /** Whether {@code f} is of a subclass of File's with a {@code method} of its own, which the call is then for. */
    private static boolean overrides(File f, String method) {
        return f != null
                && f.getClass() != File.class
                && OVERRIDDEN.get(f.getClass()).contains(method);
    }

    /** The file a subclass's {@code super.exists()} and the like ask about: File's own answer, not the override's. */
    public static File asFile(File f) {
        return new File(f.getPath());
    }

    @InsteadOf("java.io.File#getAbsolutePath")
    public static String file_getAbsolutePath(File f) {
        if (overrides(f, "getAbsolutePath()")) {
            return f.getAbsolutePath();
        }
        String dir = SystemRt.propertyNow("user.dir", "/");
        return f.isAbsolute()
                ? f.getPath()
                : f.getPath().isEmpty() ? dir : (dir.endsWith("/") ? dir : dir + "/") + f.getPath();
    }

    @InsteadOf("java.io.File#getAbsoluteFile")
    public static File file_getAbsoluteFile(File f) {
        if (overrides(f, "getAbsoluteFile()")) {
            return f.getAbsoluteFile();
        }
        return new File(file_getAbsolutePath(f));
    }

    /** {@code File.toURI}: the absolute path, with a trailing slash if it is a directory on the node's disk. */
    @InsteadOf("java.io.File#toURI")
    public static java.net.URI file_toURI(File f) {
        if (overrides(f, "toURI()")) {
            return f.toURI();
        }
        String p = RunFileSystem.runPath(file_getAbsolutePath(f));
        if (!p.endsWith("/") && file_isDirectory(f)) {
            p += "/";
        }
        try {
            return new java.net.URI("file", null, p.startsWith("//") ? "//" + p : p, null);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @InsteadOf("java.nio.file.Path#toAbsolutePath")
    public static Path path_toAbsolutePath(Path p) {
        return p.isAbsolute() ? p : p.getFileSystem().getPath(file_getAbsolutePath(new File(p.toString())));
    }

    @InsteadOf("java.nio.file.Path#toUri")
    public static java.net.URI path_toUri(Path p) {
        if (foreign(p)) {
            return p.toUri();
        }
        return uri(file_toURI(new File(path_toAbsolutePath(p).toString())));
    }

    /**
     * A File's as a Path gives it: with an empty authority, and ASCII only. The name's own characters are encoded, as they
     * are: {@code URI.toASCIIString} would compose an e and its accent to one, which names another file.
     */
    static java.net.URI uri(java.net.URI ofFile) {
        StringBuilder uri = new StringBuilder("file://");
        for (byte b : ofFile.toString().substring("file:".length()).getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            if (b >= 0) {
                uri.append((char) b);
            } else {
                uri.append('%').append(java.util.HexFormat.of().withUpperCase().toHexDigits(b));
            }
        }
        return java.net.URI.create(uri.toString());
    }

    /** Without links, a real path is the absolute one, normalised, of a file that exists. */
    @InsteadOf("java.nio.file.Path#toRealPath")
    public static Path path_toRealPath(Path p, java.nio.file.LinkOption... options) throws IOException {
        if (foreign(p)) {
            return p.toRealPath(options);
        }
        if (!files_exists(p)) {
            throw disks(ctx()).belowAFile(ctx(), path(p)) == null
                    ? new NoSuchFileException(p.toString())
                    : new java.nio.file.FileSystemException(p.toString(), null, "Not a directory");
        }
        return Path.of(path(p));
    }

    // ---- the stand-in streams ----

    public static void openWrite(String path, boolean append) throws IOException {
        Ctx c = ctx();
        disks(c).open(c, path, append);
    }

    public static void write(OpenFile open, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        disks(c).append(c, open, b, off, len);
    }

    public static void openRead(String path) throws IOException {
        Ctx c = ctx();
        disks(c).openRead(c, path);
    }

    public static int read(OpenFile open, long position, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        return disks(c).read(c, open, position, b, off, len);
    }

    /** From where {@code open} is, which moves on with it, in one step. */
    public static int read(OpenFile open, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        return disks(c).read(c, open, b, off, len);
    }

    public static long size(String path) {
        Ctx c = ctx();
        return disks(c).length(c, path);
    }

    public static void sync(OpenFile open) throws IOException {
        Ctx c = ctx();
        disks(c).sync(c, open);
    }

    // ---- the JDK's classes that would open a file themselves: given a stream on the disk instead ----

    public static java.io.OutputStream openOut(String name) throws java.io.FileNotFoundException {
        return new determino.replace.java.io.FileOutputStream(name);
    }

    public static java.io.OutputStream openOut(File f) throws java.io.FileNotFoundException {
        return new determino.replace.java.io.FileOutputStream(f);
    }

    public static java.io.InputStream openIn(File f) throws java.io.FileNotFoundException {
        return new determino.replace.java.io.FileInputStream(f);
    }

    public static java.io.InputStream openIn(Path p) throws IOException {
        return files_newInputStream(p);
    }

    // ---- RandomAccessFile and FileChannel ----

    /** False if there is none and {@code create} isn't set; see {@link Disks#openFile}. */
    public static boolean openFile(String path, boolean create, boolean createNew, boolean truncate)
            throws IOException {
        Ctx c = ctx();
        return disks(c).openFile(c, path, create, createNew, truncate);
    }

    /** The file just opened at {@code path}: to be asked for before another step. */
    public static OpenFile opened(String path) {
        Ctx c = ctx();
        return disks(c).opened(c, path);
    }

    public static void writeAt(OpenFile open, long position, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        disks(c).writeAt(c, open, position, b, off, len);
    }

    /** Where {@code open} is, which moves on with it, in one step. */
    public static void writeAt(OpenFile open, byte[] b, int off, int len) throws IOException {
        Ctx c = ctx();
        disks(c).writeAt(c, open, b, off, len);
    }

    public static void truncate(OpenFile open, long size) throws IOException {
        Ctx c = ctx();
        disks(c).truncate(c, open, size);
    }

    /** Whether {@code open} is; a step. */
    public static boolean isOpen(OpenFile open) {
        Ctx c = ctx();
        return disks(c).isOpen(c, open);
    }

    /**
     * Whether {@code open} was closed before an operation on it, whose own step looks again: so a step only where it was,
     * for a search to see that this look could have come first.
     */
    public static boolean closed(OpenFile open) {
        return !open.open && !isOpen(open);
    }

    /** Closes it; false if it was closed. */
    public static boolean close(OpenFile open) {
        Ctx c = ctx();
        if (!open.open || c.engine().over()) {
            boolean was = open.open;
            open.open = false;
            return was;
        }
        return disks(c).close(c, open);
    }

    /** Where an open file's next read or write is. */
    public static long at(OpenFile open) throws IOException {
        Ctx c = ctx();
        return disks(c).at(c, open);
    }

    public static void seek(OpenFile open, long to) throws IOException {
        Ctx c = ctx();
        disks(c).seek(c, open, to);
    }

    /** Moves on by {@code n}, not past the file's end; by how much it did. */
    public static long skip(OpenFile open, long n) throws IOException {
        Ctx c = ctx();
        return disks(c).skip(c, open, n);
    }

    public static long available(OpenFile open) throws IOException {
        Ctx c = ctx();
        return disks(c).available(c, open);
    }

    /** An open file's size. */
    public static long size(OpenFile open) throws IOException {
        Ctx c = ctx();
        return disks(c).size(c, open);
    }

    public static java.nio.MappedByteBuffer map(OpenFile open, String mode, long position, long size)
            throws IOException {
        Ctx c = ctx();
        return disks(c).map(c, open, mode, position, size);
    }

    /** {@code MappedByteBuffer.force()}: {@code msync}. */
    @InsteadOf("java.nio.MappedByteBuffer#force")
    public static java.nio.MappedByteBuffer mapped_force(java.nio.MappedByteBuffer view) {
        Ctx c = ctx();
        disks(c).force(c, view);
        return view;
    }

    /** {@code force(index, length)}: the whole mapping, here. */
    @InsteadOf("java.nio.MappedByteBuffer#force")
    public static java.nio.MappedByteBuffer mapped_force(java.nio.MappedByteBuffer view, int index, int length) {
        return mapped_force(view);
    }

    /** Deletes a file if it's there (a channel's {@code DELETE_ON_CLOSE}, which on Linux goes as it is opened). */
    public static void deletePath(String path) throws IOException {
        Ctx c = ctx();
        if (!c.engine().over()) {
            disks(c).delete(c, path);
        }
    }

    public static boolean lock(OpenFile open, boolean wait) throws IOException {
        Ctx c = ctx();
        return disks(c).lock(c, open, wait);
    }

    /** Throws {@code OverlappingFileLockException} if this process holds the file's lock. */
    public static void checkOverlap(OpenFile open) {
        Ctx c = ctx();
        disks(c).checkOverlap(c, open);
    }

    public static void unlock(OpenFile open) {
        Ctx c = ctx();
        if (!c.engine().over()) {
            disks(c).unlock(c, open);
        }
    }

    // ---- jars: the JDK's own ZipFile, on the class path's as the host has them ----

    /**
     * Before {@code new JarFile(file, ..)} or {@code new ZipFile(file, ..)}: goes on if the file is one of the class path's
     * that the run hasn't changed. A file that isn't there is the JDK's exception; a jar the run wrote is on its own disk,
     * where the JDK's code can't read it.
     */
    public static void openingJar(Object file, String what) throws java.io.IOException {
        HostRt.opensJar(false);
        if (file == null) {
            return; // The JDK's NullPointerException.
        }
        String path = path(file.toString());
        Ctx c = ctx();
        if (!disks(c).exists(c, path)) {
            throw new java.nio.file.NoSuchFileException(file.toString());
        }
        if (disks(c).isDirectory(c, path)) {
            throw new java.io.FileNotFoundException(file + " (Is a directory)");
        }
        if (!disks(c).isClassPaths(c, path)) {
            Rt.unsupported(what + " of " + path
                    + ", a file of the run's own disk: the JDK reads a jar from the host's (not modelled)");
        }
        HostRt.opensJar(true);
    }

    public static void openedJar() {
        HostRt.opensJar(false);
    }

    /**
     * What to throw where nothing is at {@code path} and the JDK finds out by reading its attributes: from JDK 25 on that
     * says no such file, also where the path goes on through a file; before, "Not a directory", as every other call does.
     */
    private static IOException noAttributes(Ctx c, String path) {
        return Runtime.version().feature() >= 25 ? new NoSuchFileException(path) : disks(c).missing(c, path);
    }

    /** What a stream throws for a path where nothing is. */
    public static java.io.FileNotFoundException notFound(String path) {
        return disks(ctx()).notFound(ctx(), path);
    }

    /** What to throw for a path where nothing is. */
    public static IOException missing(String path) {
        return disks(ctx()).missing(ctx(), path);
    }

    // ---- java.io.File: file_method(the file, its arguments) ----

    /** Whether a File of no name is the current directory (from JDK 25) or nothing at all. */
    private static final boolean EMPTY_IS_HERE = Runtime.version().feature() >= 25;

    private static boolean nothing(File f) {
        return !EMPTY_IS_HERE && f.getPath().isEmpty();
    }

    @InsteadOf("java.io.File#exists")
    public static boolean file_exists(File f) {
        if (overrides(f, "exists()")) {
            return f.exists();
        }
        Ctx c = ctx();
        return !nothing(f) && disks(c).exists(c, path(f));
    }

    @InsteadOf("java.io.File#isFile")
    public static boolean file_isFile(File f) {
        if (overrides(f, "isFile()")) {
            return f.isFile();
        }
        Ctx c = ctx();
        return disks(c).isFile(c, path(f));
    }

    @InsteadOf("java.io.File#isDirectory")
    public static boolean file_isDirectory(File f) {
        if (overrides(f, "isDirectory()")) {
            return f.isDirectory();
        }
        Ctx c = ctx();
        return !nothing(f) && disks(c).isDirectory(c, path(f));
    }

    @InsteadOf("java.io.File#length")
    public static long file_length(File f) {
        if (overrides(f, "length()")) {
            return f.length();
        }
        Ctx c = ctx();
        return Math.max(0, disks(c).length(c, path(f)));
    }

    @InsteadOf("java.io.File#delete")
    public static boolean file_delete(File f) {
        if (overrides(f, "delete()")) {
            return f.delete();
        }
        Ctx c = ctx();
        try {
            return disks(c).delete(c, path(f));
        } catch (IOException e) {
            return false; // A directory that isn't empty.
        }
    }

    @InsteadOf("java.io.File#deleteOnExit")
    public static void file_deleteOnExit(File f) {
        if (overrides(f, "deleteOnExit()")) {
            f.deleteOnExit();
            return;
        }
        Ctx c = ctx();
        Machine.of(c).world.nodes.deleteOnExit(c, path(f));
    }

    @InsteadOf("java.io.File#mkdir")
    public static boolean file_mkdir(File f) {
        if (overrides(f, "mkdir()")) {
            return f.mkdir();
        }
        Ctx c = ctx();
        return disks(c).mkdir(c, path(f));
    }

    @InsteadOf("java.io.File#mkdirs")
    public static boolean file_mkdirs(File f) {
        if (overrides(f, "mkdirs()")) {
            return f.mkdirs();
        }
        Ctx c = ctx();
        return disks(c).mkdirs(c, path(f));
    }

    @InsteadOf("java.io.File#list")
    public static String[] file_list(File f) {
        if (overrides(f, "list()")) {
            return f.list();
        }
        if (nothing(f)) {
            return null;
        }
        Ctx c = ctx();
        List<String> names = disks(c).list(c, path(f));
        return names == null ? null : names.toArray(String[]::new);
    }

    @InsteadOf("java.io.File#listFiles")
    public static File[] file_listFiles(File f) {
        if (overrides(f, "listFiles()")) {
            return f.listFiles();
        }
        String[] names = file_list(f);
        if (names == null) {
            return null;
        }
        File[] out = new File[names.length];
        for (int i = 0; i < names.length; i++) {
            out[i] = new File(f, names[i]);
        }
        return out;
    }

    @InsteadOf("java.io.File#renameTo")
    public static boolean file_renameTo(File f, File to) {
        if (overrides(f, "renameTo(File)")) {
            return f.renameTo(to);
        }
        Ctx c = ctx();
        return disks(c).rename(c, path(f), path(to));
    }

    @InsteadOf("java.io.File#createNewFile")
    public static boolean file_createNewFile(File f) throws IOException {
        if (overrides(f, "createNewFile()")) {
            return f.createNewFile();
        }
        Ctx c = ctx();
        try {
            return disks(c).createNew(c, path(f));
        } catch (java.nio.file.NoSuchFileException e) {
            throw new IOException("No such file or directory"); // java.io.File's own words.
        } catch (java.nio.file.FileSystemException e) {
            throw new IOException(e.getReason());
        }
    }

    @InsteadOf("java.io.File.createTempFile")
    public static File file_createTempFile(String prefix, String suffix) throws IOException {
        return file_createTempFile(prefix, suffix, null);
    }

    @InsteadOf("java.io.File.createTempFile")
    public static File file_createTempFile(String prefix, String suffix, File dir) throws IOException {
        if (prefix.length() < 3) {
            throw new IllegalArgumentException("Prefix string \"" + prefix + "\" too short: length must be at least 3");
        }
        String name = temp(null, prefix, suffix).getFileName().toString();
        File f = new File(dir == null ? new File(SystemRt.propertyNow("java.io.tmpdir", "/tmp")) : dir, name);
        file_createNewFile(f);
        return f;
    }

    @InsteadOf("java.io.File#listFiles")
    public static File[] file_listFiles(File f, java.io.FilenameFilter filter) {
        if (overrides(f, "listFiles(FilenameFilter)")) {
            return f.listFiles(filter);
        }
        File[] all = file_listFiles(f);
        return all == null
                ? null
                : java.util.Arrays.stream(all)
                        .filter(x -> filter == null || filter.accept(f, x.getName()))
                        .toArray(File[]::new);
    }

    @InsteadOf("java.io.File#listFiles")
    public static File[] file_listFiles(File f, java.io.FileFilter filter) {
        if (overrides(f, "listFiles(FileFilter)")) {
            return f.listFiles(filter);
        }
        File[] all = file_listFiles(f);
        return all == null
                ? null
                : java.util.Arrays.stream(all)
                        .filter(x -> filter == null || filter.accept(x))
                        .toArray(File[]::new);
    }

    @InsteadOf("java.io.File#list")
    public static String[] file_list(File f, java.io.FilenameFilter filter) {
        if (overrides(f, "list(FilenameFilter)")) {
            return f.list(filter);
        }
        String[] all = file_list(f);
        return all == null
                ? null
                : java.util.Arrays.stream(all)
                        .filter(n -> filter == null || filter.accept(f, n))
                        .toArray(String[]::new);
    }

    @InsteadOf("java.io.File#lastModified")
    public static long file_lastModified(File f) {
        if (overrides(f, "lastModified()")) {
            return f.lastModified();
        }
        Ctx c = ctx();
        return disks(c).modified(c, path(f));
    }

    @InsteadOf("java.io.File#setLastModified")
    public static boolean file_setLastModified(File f, long time) {
        if (overrides(f, "setLastModified(long)")) {
            return f.setLastModified(time);
        }
        if (time < 0) {
            throw new IllegalArgumentException("Negative time");
        }
        Ctx c = ctx();
        return disks(c).setModified(c, path(f), time);
    }

    @InsteadOf("java.io.File#canWrite")
    public static boolean file_canWrite(File f) {
        if (overrides(f, "canWrite()")) {
            return f.canWrite();
        }
        Ctx c = ctx();
        return disks(c).writable(c, path(f));
    }

    @InsteadOf("java.io.File#canRead")
    public static boolean file_canRead(File f) {
        if (overrides(f, "canRead()")) {
            return f.canRead();
        }
        return file_exists(f);
    }

    @InsteadOf("java.io.File#canExecute")
    public static boolean file_canExecute(File f) {
        if (overrides(f, "canExecute()")) {
            return f.canExecute();
        }
        Ctx c = ctx();
        return disks(c).executable(c, path(f));
    }

    @InsteadOf("java.io.File#setReadOnly")
    public static boolean file_setReadOnly(File f) {
        if (overrides(f, "setReadOnly()")) {
            return f.setReadOnly();
        }
        Ctx c = ctx();
        return disks(c).setReadOnly(c, path(f), true);
    }

    @InsteadOf("java.io.File#setWritable")
    public static boolean file_setWritable(File f, boolean writable) {
        if (overrides(f, "setWritable(boolean)")) {
            return f.setWritable(writable);
        }
        Ctx c = ctx();
        return disks(c).setReadOnly(c, path(f), !writable);
    }

    @InsteadOf("java.io.File#setWritable")
    public static boolean file_setWritable(File f, boolean writable, boolean ownerOnly) {
        if (overrides(f, "setWritable(boolean,boolean)")) {
            return f.setWritable(writable, ownerOnly);
        }
        return file_setWritable(f, writable);
    }

    @InsteadOf("java.io.File#setExecutable")
    public static boolean file_setExecutable(File f, boolean executable) {
        if (overrides(f, "setExecutable(boolean)")) {
            return f.setExecutable(executable);
        }
        return setExecutable(f, executable, Disks.OWNER);
    }

    @InsteadOf("java.io.File#setExecutable")
    public static boolean file_setExecutable(File f, boolean executable, boolean ownerOnly) {
        if (overrides(f, "setExecutable(boolean,boolean)")) {
            return f.setExecutable(executable, ownerOnly);
        }
        return setExecutable(f, executable, ownerOnly ? Disks.OWNER : Disks.OWNER | Disks.OTHERS);
    }

    private static boolean setExecutable(File f, boolean executable, int who) {
        if (!executable && file_isDirectory(f)) {
            Rt.unsupported("java.io.File.setExecutable(false) of a directory (everyone can look in the run's)");
        }
        Ctx c = ctx();
        return disks(c).setExecutable(c, path(f), executable, who);
    }

    @InsteadOf("java.io.File#setReadable")
    public static boolean file_setReadable(File f, boolean readable) {
        if (overrides(f, "setReadable(boolean)")) {
            return f.setReadable(readable);
        }
        return setReadable(f, readable);
    }

    @InsteadOf("java.io.File#setReadable")
    public static boolean file_setReadable(File f, boolean readable, boolean ownerOnly) {
        if (overrides(f, "setReadable(boolean,boolean)")) {
            return f.setReadable(readable, ownerOnly);
        }
        return setReadable(f, readable);
    }

    /** Everyone can read the run's files: to say so of one changes nothing. */
    private static boolean setReadable(File f, boolean readable) {
        boolean there = file_exists(f);
        if (there && !readable) {
            Rt.unsupported("java.io.File.setReadable(false) (everyone can read the run's files)");
        }
        return there;
    }

    /** The store's ({@link #files_getFileStore}); 0 where there is no such file, as the JDK has it. */
    @InsteadOf("java.io.File#getTotalSpace")
    public static long file_getTotalSpace(File f) {
        return overrides(f, "getTotalSpace()") ? f.getTotalSpace() : file_exists(f) ? STORE_BYTES : 0;
    }

    @InsteadOf("java.io.File#getFreeSpace")
    public static long file_getFreeSpace(File f) {
        return overrides(f, "getFreeSpace()") ? f.getFreeSpace() : file_exists(f) ? STORE_BYTES / 2 : 0;
    }

    @InsteadOf("java.io.File#getUsableSpace")
    public static long file_getUsableSpace(File f) {
        return overrides(f, "getUsableSpace()") ? f.getUsableSpace() : file_exists(f) ? STORE_BYTES / 2 : 0;
    }

    @InsteadOf("java.io.File.listRoots")
    public static File[] file_listRoots() {
        return new File[] {new File("/")};
    }

    /** Without links, a canonical path is the absolute one, normalised. */
    @InsteadOf("java.io.File#getCanonicalPath")
    public static String file_getCanonicalPath(File f) throws IOException {
        if (overrides(f, "getCanonicalPath()")) {
            return f.getCanonicalPath();
        }
        return path(f);
    }

    @InsteadOf("java.io.File#getCanonicalFile")
    public static File file_getCanonicalFile(File f) throws IOException {
        if (overrides(f, "getCanonicalFile()")) {
            return f.getCanonicalFile();
        }
        return new File(path(f));
    }

    // ---- java.nio.file.Files ----

    @InsteadOf("java.nio.file.Files.exists")
    public static boolean files_exists(Path p, java.nio.file.LinkOption... options) {
        if (foreign(p)) {
            return Files.exists(p, options);
        }
        Ctx c = ctx();
        return disks(c).exists(c, path(p));
    }

    @InsteadOf("java.nio.file.Files.notExists")
    public static boolean files_notExists(Path p, java.nio.file.LinkOption... options) {
        if (foreign(p)) {
            return Files.notExists(p, options);
        }
        // Before JDK 25 it can't tell where the path goes on through a file: neither is said of that.
        return !files_exists(p, options)
                && (Runtime.version().feature() >= 25 || disks(ctx()).belowAFile(ctx(), path(p)) == null);
    }

    @InsteadOf("java.nio.file.Files.isDirectory")
    public static boolean files_isDirectory(Path p, java.nio.file.LinkOption... options) {
        if (foreign(p)) {
            return Files.isDirectory(p, options);
        }
        Ctx c = ctx();
        return disks(c).isDirectory(c, path(p));
    }

    @InsteadOf("java.nio.file.Files.isRegularFile")
    public static boolean files_isRegularFile(Path p, java.nio.file.LinkOption... options) {
        if (foreign(p)) {
            return Files.isRegularFile(p, options);
        }
        Ctx c = ctx();
        return disks(c).isFile(c, path(p));
    }

    @InsteadOf("java.nio.file.Files.readAllBytes")
    public static byte[] files_readAllBytes(Path p) throws IOException {
        if (foreign(p)) {
            return Files.readAllBytes(p);
        }
        Ctx c = ctx();
        return disks(c).readAll(c, path(p));
    }

    @InsteadOf("java.nio.file.Files.readString")
    public static String files_readString(Path p) throws IOException {
        if (foreign(p)) {
            return Files.readString(p);
        }
        return files_readString(p, StandardCharsets.UTF_8);
    }

    @InsteadOf("java.nio.file.Files.readString")
    public static String files_readString(Path p, Charset cs) throws IOException {
        if (foreign(p)) {
            return Files.readString(p, cs);
        }
        // A decoder's own way with bytes that aren't text in it is to throw; a String's constructor replaces them.
        return cs.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(files_readAllBytes(p)))
                .toString();
    }

    @InsteadOf("java.nio.file.Files.readAllLines")
    public static List<String> files_readAllLines(Path p) throws IOException {
        if (foreign(p)) {
            return Files.readAllLines(p);
        }
        return files_readAllLines(p, StandardCharsets.UTF_8);
    }

    @InsteadOf("java.nio.file.Files.write")
    public static Path files_write(Path p, byte[] bytes, OpenOption... options) throws IOException {
        if (foreign(p)) {
            return Files.write(p, bytes, options);
        }
        Ctx c = ctx();
        List<OpenOption> o = writing(options);
        disks(c).writeAll(c, path(p), bytes, o.isEmpty() ? Disks.REPLACE : o, true);
        return p;
    }

    /** A call's options, from the program's array: its stores to that may still be on their way to memory. */
    private static <T> List<T> given(T[] options) {
        CrossingsRt.arrays();
        return List.of(options);
    }

    /** Options to open a file for writing with, checked as the JDK checks them. */
    private static List<OpenOption> writing(OpenOption... options) {
        List<OpenOption> o = given(options);
        if (o.contains(StandardOpenOption.READ)) {
            throw new IllegalArgumentException("READ not allowed");
        }
        if (o.contains(StandardOpenOption.APPEND) && o.contains(StandardOpenOption.TRUNCATE_EXISTING)) {
            throw new IllegalArgumentException("APPEND + TRUNCATE_EXISTING not allowed");
        }
        return o;
    }

    /** Text as bytes, or an exception if the charset hasn't a character of it. */
    private static byte[] encoded(CharSequence s, Charset cs) throws IOException {
        java.nio.ByteBuffer b = cs.newEncoder().encode(java.nio.CharBuffer.wrap(s));
        byte[] bytes = new byte[b.remaining()];
        b.get(bytes);
        return bytes;
    }

    @InsteadOf("java.nio.file.Files.writeString")
    public static Path files_writeString(Path p, CharSequence s, OpenOption... options) throws IOException {
        if (foreign(p)) {
            return Files.writeString(p, s, options);
        }
        return files_write(p, encoded(s, StandardCharsets.UTF_8), options);
    }

    @InsteadOf("java.nio.file.Files.writeString")
    public static Path files_writeString(Path p, CharSequence s, Charset cs, OpenOption... options) throws IOException {
        if (foreign(p)) {
            return Files.writeString(p, s, cs, options);
        }
        return files_write(p, encoded(s, cs), options);
    }

    /** What a new file is to have from the start: its permissions, which the run's disk doesn't keep; the JDK knows no others here. */
    private static void initial(java.nio.file.attribute.FileAttribute<?>... attrs) {
        for (java.nio.file.attribute.FileAttribute<?> attr : given(attrs)) {
            if (!attr.name().equals("posix:permissions")) {
                throw new UnsupportedOperationException("'" + attr.name() + "' not supported as initial attribute");
            }
        }
    }

    @InsteadOf("java.nio.file.Files.createDirectories")
    public static Path files_createDirectories(Path p, java.nio.file.attribute.FileAttribute<?>... attrs)
            throws IOException {
        if (foreign(p)) {
            return Files.createDirectories(p, attrs);
        }
        initial(attrs);
        Ctx c = ctx();
        String path = path(p);
        if (!disks(c).mkdirs(c, path) && !disks(c).isDirectory(c, path)) {
            String below = disks(c).belowAFile(c, path); // The first that can't be made.
            throw disks(c).exists(c, path)
                    ? new FileAlreadyExistsException(path)
                    : disks(c).missing(c, below == null ? path : below);
        }
        return p;
    }

    @InsteadOf("java.nio.file.Files.createDirectory")
    public static Path files_createDirectory(Path p, java.nio.file.attribute.FileAttribute<?>... attrs)
            throws IOException {
        if (foreign(p)) {
            return Files.createDirectory(p, attrs);
        }
        initial(attrs);
        Ctx c = ctx();
        String path = path(p);
        if (!disks(c).mkdir(c, path)) {
            throw disks(c).exists(c, path) ? new FileAlreadyExistsException(path) : disks(c).missing(c, path);
        }
        return p;
    }

    @InsteadOf("java.nio.file.Files.createFile")
    public static Path files_createFile(Path p, java.nio.file.attribute.FileAttribute<?>... attrs) throws IOException {
        if (foreign(p)) {
            return Files.createFile(p, attrs);
        }
        initial(attrs);
        Ctx c = ctx();
        if (!disks(c).createNew(c, path(p))) {
            throw new FileAlreadyExistsException(path(p));
        }
        return p;
    }

    @InsteadOf("java.nio.file.Files.delete")
    public static void files_delete(Path p) throws IOException {
        if (foreign(p)) {
            Files.delete(p);
            return;
        }
        Ctx c = ctx();
        if (!disks(c).delete(c, path(p))) {
            throw disks(c).missing(c, path(p));
        }
    }

    @InsteadOf("java.nio.file.Files.deleteIfExists")
    public static boolean files_deleteIfExists(Path p) throws IOException {
        if (foreign(p)) {
            return Files.deleteIfExists(p);
        }
        Ctx c = ctx();
        String path = path(p);
        boolean deleted = disks(c).delete(c, path);
        if (!deleted && disks(c).belowAFile(c, path) != null) {
            throw disks(c).missing(c, path);
        }
        return deleted;
    }

    @InsteadOf("java.nio.file.Files.size")
    public static long files_size(Path p) throws IOException {
        if (foreign(p)) {
            return Files.size(p);
        }
        Ctx c = ctx();
        long n = disks(c).length(c, path(p));
        if (n < 0) {
            throw noAttributes(c, path(p));
        }
        return n;
    }

    @InsteadOf("java.nio.file.Files.move")
    public static Path files_move(Path from, Path to, java.nio.file.CopyOption... options) throws IOException {
        if (foreign(from) && foreign(to)) {
            return Files.move(from, to, options);
        }
        Ctx c = ctx();
        String a = path(from);
        String b = path(to);
        if (!disks(c).exists(c, a)) {
            throw noAttributes(c, a);
        }
        List<java.nio.file.CopyOption> o = given(options);
        boolean replace = o.contains(java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                || o.contains(java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        if (!a.equals(b) && disks(c).exists(c, b) && !replace) {
            throw new FileAlreadyExistsException(b);
        }
        if (b.startsWith(a.equals("/") ? a : a + "/") && !a.equals(b) && disks(c).isDirectory(c, a)) {
            throw new java.nio.file.FileSystemException(a, b, "Invalid argument"); // Into itself.
        }
        if (!a.equals(b) && !disks(c).rename(c, a, b)) {
            throw disks(c).isDirectory(c, b)
                    ? new java.nio.file.DirectoryNotEmptyException(b)
                    : disks(c).missing(c, a, b);
        }
        return to;
    }

    @InsteadOf("java.nio.file.Files.newInputStream")
    public static java.io.InputStream files_newInputStream(Path p, OpenOption... options) throws IOException {
        if (foreign(p)) {
            return Files.newInputStream(p, options);
        }
        for (OpenOption o : given(options)) {
            if (o == StandardOpenOption.APPEND || o == StandardOpenOption.WRITE) {
                throw new UnsupportedOperationException("'" + o + "' not allowed");
            }
        }
        String path = path(p);
        if (disks(ctx()).isDirectory(ctx(), path)) {
            // As the JDK's: a directory opens, and reading it fails (open(2) lets an O_RDONLY open of one through).
            return new java.io.InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("Is a directory");
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    throw new IOException("Is a directory");
                }
            };
        }
        try {
            return new determino.replace.java.io.FileInputStream(path);
        } catch (java.io.FileNotFoundException e) {
            throw disks(ctx()).missing(ctx(), path); // The JDK's own: as a channel would say it.
        }
    }

    /** As the JDK's: no options are {@code CREATE}, {@code TRUNCATE_EXISTING}, {@code WRITE}. */
    @InsteadOf("java.nio.file.Files.newOutputStream")
    public static java.io.OutputStream files_newOutputStream(Path p, OpenOption... options) throws IOException {
        if (foreign(p)) {
            return Files.newOutputStream(p, options);
        }
        List<OpenOption> o = writing(options);
        String path = path(p);
        boolean append = o.contains(StandardOpenOption.APPEND);
        boolean create = o.isEmpty() || o.contains(StandardOpenOption.CREATE);
        boolean truncate = o.isEmpty() || o.contains(StandardOpenOption.TRUNCATE_EXISTING);
        if (o.contains(StandardOpenOption.CREATE_NEW)) {
            openFile(path, false, true, false);
        } else if (!create && !openFile(path, false, false, false)) {
            throw new NoSuchFileException(path);
        } else if (!append && !truncate) {
            // From the start, over what is there: a longer file keeps its end.
            openFile(path, create, false, false);
            return determino.replace.java.io.FileOutputStream.$determino$over(path);
        }
        try {
            return new determino.replace.java.io.FileOutputStream(path, append);
        } catch (java.io.FileNotFoundException e) {
            if (files_isDirectory(p)) {
                throw Disks.isADirectory(path);
            }
            throw files_exists(p) ? new java.nio.file.AccessDeniedException(path) : disks(ctx()).missing(ctx(), path);
        }
    }

    @InsteadOf("java.nio.file.Files.newByteChannel")
    public static java.nio.channels.SeekableByteChannel files_newByteChannel(Path p, OpenOption... options)
            throws IOException {
        if (foreign(p)) {
            return Files.newByteChannel(p, options);
        }
        return determino.replace.java.nio.channels.FileChannel.open(p, new java.util.HashSet<>(given(options)));
    }

    @InsteadOf("java.nio.file.Files.newByteChannel")
    public static java.nio.channels.SeekableByteChannel files_newByteChannel(
            Path p, java.util.Set<? extends OpenOption> options, java.nio.file.attribute.FileAttribute<?>... attrs)
            throws IOException {
        if (foreign(p)) {
            return Files.newByteChannel(p, options, attrs);
        }
        initial(attrs);
        return determino.replace.java.nio.channels.FileChannel.open(p, options);
    }

    @InsteadOf("java.nio.file.Files.newBufferedReader")
    public static java.io.BufferedReader files_newBufferedReader(Path p) throws IOException {
        if (foreign(p)) {
            return Files.newBufferedReader(p);
        }
        return files_newBufferedReader(p, StandardCharsets.UTF_8);
    }

    @InsteadOf("java.nio.file.Files.newBufferedReader")
    public static java.io.BufferedReader files_newBufferedReader(Path p, Charset cs) throws IOException {
        if (foreign(p)) {
            return Files.newBufferedReader(p, cs);
        }
        return new java.io.BufferedReader(new java.io.InputStreamReader(files_newInputStream(p), cs.newDecoder()));
    }

    @InsteadOf("java.nio.file.Files.newBufferedWriter")
    public static java.io.BufferedWriter files_newBufferedWriter(Path p, OpenOption... options) throws IOException {
        if (foreign(p)) {
            return Files.newBufferedWriter(p, options);
        }
        return files_newBufferedWriter(p, StandardCharsets.UTF_8, options);
    }

    @InsteadOf("java.nio.file.Files.newBufferedWriter")
    public static java.io.BufferedWriter files_newBufferedWriter(Path p, Charset cs, OpenOption... options)
            throws IOException {
        if (foreign(p)) {
            return Files.newBufferedWriter(p, cs, options);
        }
        return new java.io.BufferedWriter(
                new java.io.OutputStreamWriter(files_newOutputStream(p, options), cs.newEncoder()));
    }

    @InsteadOf("java.nio.file.Files.lines")
    public static java.util.stream.Stream<String> files_lines(Path p) throws IOException {
        if (foreign(p)) {
            return Files.lines(p);
        }
        return files_lines(p, StandardCharsets.UTF_8);
    }

    @InsteadOf("java.nio.file.Files.lines")
    public static java.util.stream.Stream<String> files_lines(Path p, Charset cs) throws IOException {
        if (foreign(p)) {
            return Files.lines(p, cs);
        }
        try {
            return files_readString(p, cs).lines();
        } catch (java.nio.charset.CharacterCodingException e) {
            // The JDK reads as it goes, and says so from the stream.
            return java.util.stream.Stream.generate(() -> {
                throw new java.io.UncheckedIOException(e);
            });
        }
    }

    @InsteadOf("java.nio.file.Files.readAllLines")
    public static List<String> files_readAllLines(Path p, Charset cs) throws IOException {
        if (foreign(p)) {
            return Files.readAllLines(p, cs);
        }
        return files_readString(p, cs)
                .lines()
                .collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
    }

    /** The directory's entries, sorted by name. */
    @InsteadOf("java.nio.file.Files.list")
    public static java.util.stream.Stream<Path> files_list(Path dir) throws IOException {
        if (foreign(dir)) {
            return Files.list(dir);
        }
        Ctx c = ctx();
        List<String> names = disks(c).list(c, path(dir));
        if (names == null) {
            throw disks(c).missing(c, path(dir)) instanceof NoSuchFileException none && !disks(c).exists(c, path(dir))
                    ? none
                    : new java.nio.file.NotDirectoryException(path(dir));
        }
        return names.stream().map(dir::resolve);
    }

    @InsteadOf("java.nio.file.Files.copy")
    public static Path files_copy(Path from, Path to, java.nio.file.CopyOption... options) throws IOException {
        if (foreign(from) && foreign(to)) {
            return Files.copy(from, to, options);
        }
        if (foreign(from)) {
            if (Files.isDirectory(from)) {
                return files_createDirectory(to);
            }
            try (java.io.InputStream in = Files.newInputStream(from)) {
                files_copy(in, to, options);
            }
            return to;
        }
        if (foreign(to)) {
            Files.copy(files_newInputStream(from), to, options);
            return to;
        }
        Ctx c = ctx();
        String a = path(from);
        String b = path(to);
        List<java.nio.file.CopyOption> o = given(options);
        if (o.contains(java.nio.file.StandardCopyOption.ATOMIC_MOVE)) {
            throw new UnsupportedOperationException("Unsupported copy option: ATOMIC_MOVE");
        }
        boolean replace = o.contains(java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        boolean directory = disks(c).isDirectory(c, a);
        if (a.equals(b) && (directory || disks(c).exists(c, a))) {
            return to; // Itself: nothing to do.
        }
        byte[] data;
        try {
            data = directory ? null : disks(c).readAll(c, a);
        } catch (NoSuchFileException e) {
            throw e;
        } catch (java.nio.file.FileSystemException e) {
            throw noAttributes(c, a); // Its attributes are what the JDK reads first.
        }
        if (replace) {
            disks(c).delete(c, b); // A directory only if it is empty.
        }
        if (directory) {
            return files_createDirectory(to); // Without what is in it, as the JDK does.
        }
        disks(c).writeAll(c, b, data, List.of(StandardOpenOption.CREATE_NEW)); // Another file, even where one was.
        return to;
    }

    @InsteadOf("java.nio.file.Files.isReadable")
    public static boolean files_isReadable(Path p) {
        if (foreign(p)) {
            return Files.isReadable(p);
        }
        return files_exists(p);
    }

    @InsteadOf("java.nio.file.Files.isWritable")
    public static boolean files_isWritable(Path p) {
        if (foreign(p)) {
            return Files.isWritable(p);
        }
        Ctx c = ctx();
        return disks(c).writable(c, path(p));
    }

    @InsteadOf("java.nio.file.Files.write")
    public static Path files_write(Path p, Iterable<? extends CharSequence> lines, OpenOption... options)
            throws IOException {
        if (foreign(p)) {
            return Files.write(p, lines, options);
        }
        return files_write(p, lines, StandardCharsets.UTF_8, options);
    }

    @InsteadOf("java.nio.file.Files.write")
    public static Path files_write(Path p, Iterable<? extends CharSequence> lines, Charset cs, OpenOption... options)
            throws IOException {
        if (foreign(p)) {
            return Files.write(p, lines, cs, options);
        }
        StringBuilder s = new StringBuilder();
        for (CharSequence l : lines) {
            s.append(l).append(System.lineSeparator());
        }
        return files_write(p, encoded(s, cs), options);
    }

    // ---- the rest of java.nio.file.Files ----

    /** What {@code readAttributes} gives: from the disk, at the moment asked. */
    private record Attributes(boolean directory, long size, long modified, String key)
            implements java.nio.file.attribute.BasicFileAttributes {
        public java.nio.file.attribute.FileTime lastModifiedTime() {
            return java.nio.file.attribute.FileTime.fromMillis(modified);
        }

        public java.nio.file.attribute.FileTime lastAccessTime() {
            return lastModifiedTime();
        }

        public java.nio.file.attribute.FileTime creationTime() {
            return lastModifiedTime();
        }

        public boolean isRegularFile() {
            return !directory;
        }

        public boolean isDirectory() {
            return directory;
        }

        public boolean isSymbolicLink() {
            return false;
        }

        public boolean isOther() {
            return false;
        }

        public Object fileKey() {
            return key;
        }
    }

    private static Attributes attributes(String path) throws IOException {
        Ctx c = ctx();
        Disks d = disks(c);
        if (d.isDirectory(c, path)) {
            return new Attributes(true, 0, d.modified(c, path), path);
        }
        long n = d.length(c, path);
        if (n < 0) {
            throw noAttributes(c, path);
        }
        return new Attributes(false, n, d.modified(c, path), path);
    }

    @SuppressWarnings("unchecked")
    @InsteadOf("java.nio.file.Files.readAttributes")
    public static <A extends java.nio.file.attribute.BasicFileAttributes> A files_readAttributes(
            Path p, Class<A> type, java.nio.file.LinkOption... options) throws IOException {
        if (foreign(p)) {
            return Files.readAttributes(p, type, options);
        }
        if (type.isAssignableFrom(Posix.class)) {
            return (A) posix(path(p)); // BasicFileAttributes and PosixFileAttributes: one file, one owner, its modes.
        }
        if (!type.isAssignableFrom(Attributes.class)) {
            throw new UnsupportedOperationException(
                    type.getName() + " on the simulated disk (only BasicFileAttributes and PosixFileAttributes)");
        }
        return (A) attributes(path(p));
    }

    // ---- the disk's posix attributes and its store: fixed, as the run's disk is ----

    /** Every file of the run's is {@code guest}'s, in the group {@code guest}: the disk has one user. */
    private static final java.nio.file.attribute.UserPrincipal OWNER = new Guest("guest");

    private static final java.nio.file.attribute.GroupPrincipal GROUP = new Guest("guest");

    private record Guest(String getName) implements java.nio.file.attribute.GroupPrincipal {
        @Override
        public String toString() {
            return getName; // As the JDK's say it.
        }
    }

    /** The basic attributes with the owner, the group and its modes: {@code rw-r--r--} for a file and {@code rwxr-xr-x} for a directory, as a umask of 022 leaves them, but for what {@code File.setWritable} and {@code setExecutable} changed. */
    private static final class Posix implements java.nio.file.attribute.PosixFileAttributes {
        private final Attributes basic;

        private final String modes;

        Posix(Attributes basic, String modes) {
            this.basic = basic;
            this.modes = modes;
        }

        @Override
        public java.nio.file.attribute.UserPrincipal owner() {
            return OWNER;
        }

        @Override
        public java.nio.file.attribute.GroupPrincipal group() {
            return GROUP;
        }

        @Override
        public java.util.Set<java.nio.file.attribute.PosixFilePermission> permissions() {
            return java.nio.file.attribute.PosixFilePermissions.fromString(modes);
        }

        @Override
        public java.nio.file.attribute.FileTime lastModifiedTime() {
            return basic.lastModifiedTime();
        }

        @Override
        public java.nio.file.attribute.FileTime lastAccessTime() {
            return basic.lastAccessTime();
        }

        @Override
        public java.nio.file.attribute.FileTime creationTime() {
            return basic.creationTime();
        }

        @Override
        public boolean isRegularFile() {
            return basic.isRegularFile();
        }

        @Override
        public boolean isDirectory() {
            return basic.isDirectory();
        }

        @Override
        public boolean isSymbolicLink() {
            return false;
        }

        @Override
        public boolean isOther() {
            return false;
        }

        @Override
        public long size() {
            return basic.size();
        }

        @Override
        public Object fileKey() {
            return basic.fileKey();
        }
    }

    static Posix posix(String path) throws IOException {
        Attributes basic = attributes(path);
        Ctx c = ctx();
        return new Posix(basic, disks(c).modes(c, path));
    }

    @InsteadOf("java.nio.file.Files.getOwner")
    public static java.nio.file.attribute.UserPrincipal files_getOwner(Path p, java.nio.file.LinkOption... options)
            throws IOException {
        if (foreign(p)) {
            return Files.getOwner(p, options);
        }
        posix(path(p)); // A file that isn't there is said so, as for any attribute.
        return OWNER;
    }

    @InsteadOf("java.nio.file.Files.getPosixFilePermissions")
    public static java.util.Set<java.nio.file.attribute.PosixFilePermission> files_getPosixFilePermissions(
            Path p, java.nio.file.LinkOption... options) throws IOException {
        if (foreign(p)) {
            return Files.getPosixFilePermissions(p, options);
        }
        return posix(path(p)).permissions();
    }

    @SuppressWarnings("unchecked")
    @InsteadOf("java.nio.file.Files.getFileAttributeView")
    public static <A extends java.nio.file.attribute.FileAttributeView> A files_getFileAttributeView(
            Path p, Class<A> type, java.nio.file.LinkOption... options) {
        if (foreign(p)) {
            return Files.getFileAttributeView(p, type, options);
        }
        if (type == java.nio.file.attribute.PosixFileAttributeView.class
                || type == java.nio.file.attribute.BasicFileAttributeView.class
                || type == java.nio.file.attribute.FileOwnerAttributeView.class
                || type == java.nio.file.attribute.FileAttributeView.class) {
            return (A) view(
                    p,
                    type == java.nio.file.attribute.BasicFileAttributeView.class
                            ? "basic"
                            : type == java.nio.file.attribute.FileOwnerAttributeView.class ? "owner" : "posix");
        }
        return null; // What the disk doesn't have (DOS, ACL, a user's own attributes): as a file system without them.
    }

    /**
     * The run's file attributes as a view. The setters end the run: the disk keeps no modes, owners or times but the
     * last modification ({@link #files_setLastModifiedTime}).
     */
    private static java.nio.file.attribute.PosixFileAttributeView view(Path p, String name) {
        String path = path(p);
        return new java.nio.file.attribute.PosixFileAttributeView() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public java.nio.file.attribute.PosixFileAttributes readAttributes() throws IOException {
                return posix(path);
            }

            @Override
            public void setTimes(
                    java.nio.file.attribute.FileTime lastModified,
                    java.nio.file.attribute.FileTime lastAccess,
                    java.nio.file.attribute.FileTime create)
                    throws IOException {
                if (lastModified != null) {
                    files_setLastModifiedTime(p, lastModified);
                }
                if (lastAccess != null || create != null) {
                    Rt.unsupported(
                            "PosixFileAttributeView.setTimes for the access or creation time (the run's disk keeps the last modification only)");
                }
            }

            @Override
            public void setPermissions(java.util.Set<java.nio.file.attribute.PosixFilePermission> perms) {
                Rt.unsupported("PosixFileAttributeView.setPermissions (the run's disk keeps no modes)");
            }

            @Override
            public void setOwner(java.nio.file.attribute.UserPrincipal owner) {
                Rt.unsupported("PosixFileAttributeView.setOwner (the run's disk is one user's)");
            }

            @Override
            public void setGroup(java.nio.file.attribute.GroupPrincipal group) {
                Rt.unsupported("PosixFileAttributeView.setGroup (the run's disk is one user's)");
            }

            @Override
            public java.nio.file.attribute.UserPrincipal getOwner() {
                return OWNER;
            }
        };
    }

    /** The default file system's stores are the host machine's mounts; a zip's, or a program's own system's, are theirs. */
    @InsteadOf("java.nio.file.FileSystem#getFileStores")
    public static Iterable<java.nio.file.FileStore> fileSystem_getFileStores(java.nio.file.FileSystem fs) {
        if (fs == java.nio.file.FileSystems.getDefault()) {
            Rt.unsupported("FileSystem.getFileStores: the host machine's mounts (not modelled)");
        }
        return fs.getFileStores();
    }

    /**
     * The run's disk as a store: one of 64 GB, half free, an {@code ext4} one called {@code determino}. As fixed as
     * the rest of the machine's: a program's check for room has the same answer in every run.
     */
    @InsteadOf("java.nio.file.Files.getFileStore")
    public static java.nio.file.FileStore files_getFileStore(Path p) throws IOException {
        if (foreign(p)) {
            return Files.getFileStore(p);
        }
        posix(path(p));
        return STORE;
    }

    private static final long STORE_BYTES = 64L << 30;

    private static final java.nio.file.FileStore STORE = new java.nio.file.FileStore() {
        @Override
        public String toString() {
            return "/ (determino)"; // Where it is mounted and its name, as the JDK says it.
        }

        @Override
        public String name() {
            return "determino";
        }

        @Override
        public String type() {
            return "ext4";
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public long getTotalSpace() {
            return STORE_BYTES;
        }

        @Override
        public long getUsableSpace() {
            return STORE_BYTES / 2;
        }

        @Override
        public long getUnallocatedSpace() {
            return STORE_BYTES / 2;
        }

        @Override
        public boolean supportsFileAttributeView(Class<? extends java.nio.file.attribute.FileAttributeView> type) {
            return type == java.nio.file.attribute.PosixFileAttributeView.class
                    || type == java.nio.file.attribute.BasicFileAttributeView.class
                    || type == java.nio.file.attribute.FileOwnerAttributeView.class;
        }

        @Override
        public boolean supportsFileAttributeView(String name) {
            return name.equals("posix") || name.equals("basic") || name.equals("owner");
        }

        @Override
        public <V extends java.nio.file.attribute.FileStoreAttributeView> V getFileStoreAttributeView(Class<V> type) {
            return null;
        }

        @Override
        public Object getAttribute(String attribute) throws IOException {
            throw new UnsupportedOperationException(attribute + " (the run's file store has no attributes of its own)");
        }
    };

    @InsteadOf("java.nio.file.Files.getLastModifiedTime")
    public static java.nio.file.attribute.FileTime files_getLastModifiedTime(
            Path p, java.nio.file.LinkOption... options) throws IOException {
        if (foreign(p)) {
            return Files.getLastModifiedTime(p, options);
        }
        return attributes(path(p)).lastModifiedTime();
    }

    @InsteadOf("java.nio.file.Files.setLastModifiedTime")
    public static Path files_setLastModifiedTime(Path p, java.nio.file.attribute.FileTime time) throws IOException {
        if (foreign(p)) {
            return Files.setLastModifiedTime(p, time);
        }
        Ctx c = ctx();
        if (!disks(c).setModified(c, path(p), time.toMillis())) {
            throw disks(c).missing(c, path(p));
        }
        return p;
    }

    @InsteadOf("java.nio.file.Files.isSameFile")
    public static boolean files_isSameFile(Path a, Path b) throws IOException {
        if (foreign(a) || foreign(b)) {
            return Files.isSameFile(a, b);
        }
        if (path(a).equals(path(b))) {
            return true;
        }
        for (String path : new String[] {path(a), path(b)}) {
            try {
                attributes(path);
            } catch (NoSuchFileException e) {
                throw missing(path); // The JDK asks for these in another way than for a file's attributes.
            }
        }
        return false;
    }

    @InsteadOf("java.nio.file.Files.isHidden")
    public static boolean files_isHidden(Path p) throws IOException {
        if (foreign(p)) {
            return Files.isHidden(p);
        }
        Path name = p.getFileName();
        return name != null && name.toString().startsWith(".");
    }

    @InsteadOf("java.nio.file.Files.isSymbolicLink")
    public static boolean files_isSymbolicLink(Path p) {
        if (foreign(p)) {
            return Files.isSymbolicLink(p);
        }
        return false;
    }

    @InsteadOf("java.nio.file.Files.isExecutable")
    public static boolean files_isExecutable(Path p) {
        if (foreign(p)) {
            return Files.isExecutable(p);
        }
        Ctx c = ctx();
        return disks(c).executable(c, path(p));
    }

    /** The entries of a directory, sorted by name; with a glob or a filter, those it accepts. */
    @InsteadOf("java.nio.file.Files.newDirectoryStream")
    public static java.nio.file.DirectoryStream<Path> files_newDirectoryStream(Path dir) throws IOException {
        if (foreign(dir)) {
            return Files.newDirectoryStream(dir);
        }
        return files_newDirectoryStream(dir, (java.nio.file.DirectoryStream.Filter<Path>) x -> true);
    }

    @InsteadOf("java.nio.file.Files.newDirectoryStream")
    public static java.nio.file.DirectoryStream<Path> files_newDirectoryStream(Path dir, String glob)
            throws IOException {
        if (foreign(dir)) {
            return Files.newDirectoryStream(dir, glob);
        }
        java.nio.file.PathMatcher m = java.nio.file.FileSystems.getDefault().getPathMatcher("glob:" + glob);
        return files_newDirectoryStream(
                dir, (java.nio.file.DirectoryStream.Filter<Path>) x -> m.matches(x.getFileName()));
    }

    @InsteadOf("java.nio.file.Files.newDirectoryStream")
    public static java.nio.file.DirectoryStream<Path> files_newDirectoryStream(
            Path dir, java.nio.file.DirectoryStream.Filter<? super Path> filter) throws IOException {
        if (foreign(dir)) {
            return Files.newDirectoryStream(dir, filter);
        }
        List<Path> all = files_list(dir).toList();
        List<Path> kept = new java.util.ArrayList<>();
        for (Path x : all) {
            if (filter.accept(x)) {
                kept.add(x);
            }
        }
        return new java.nio.file.DirectoryStream<>() {
            private boolean closed;
            private boolean obtained;

            @Override
            public java.util.Iterator<Path> iterator() {
                if (closed) {
                    throw new IllegalStateException("Directory stream is closed");
                }
                if (obtained) {
                    throw new IllegalStateException("Iterator already obtained");
                }
                obtained = true;
                return kept.iterator();
            }

            @Override
            public void close() {
                closed = true;
            }
        };
    }

    /** {@code Files.walk}: the tree, depth first, each directory before what is in it. */
    @InsteadOf("java.nio.file.Files.walk")
    public static java.util.stream.Stream<Path> files_walk(Path start, java.nio.file.FileVisitOption... options)
            throws IOException {
        if (foreign(start)) {
            return Files.walk(start, options);
        }
        return files_walk(start, Integer.MAX_VALUE, options);
    }

    @InsteadOf("java.nio.file.Files.walk")
    public static java.util.stream.Stream<Path> files_walk(
            Path start, int maxDepth, java.nio.file.FileVisitOption... options) throws IOException {
        if (foreign(start)) {
            return Files.walk(start, maxDepth, options);
        }
        List<Path> out = new java.util.ArrayList<>();
        attributes(path(start));
        walk(start, maxDepth, out);
        return out.stream();
    }

    /** {@code Files.find}: {@link #files_walk}, keeping what the matcher accepts, as the JDK does. */
    @InsteadOf("java.nio.file.Files.find")
    public static java.util.stream.Stream<Path> files_find(
            Path start,
            int maxDepth,
            java.util.function.BiPredicate<? super Path, ? super java.nio.file.attribute.BasicFileAttributes> matcher,
            java.nio.file.FileVisitOption... options)
            throws IOException {
        if (foreign(start)) {
            return Files.find(start, maxDepth, matcher::test, options);
        }
        List<Path> out = new java.util.ArrayList<>();
        for (Path p : files_walk(start, maxDepth, options).toList()) {
            if (matcher.test(p, attributes(path(p)))) {
                out.add(p);
            }
        }
        return out.stream();
    }

    private static void walk(Path p, int depth, List<Path> out) throws IOException {
        out.add(p);
        if (depth > 0 && files_isDirectory(p)) {
            for (Path x : files_list(p).toList()) {
                walk(x, depth - 1, out);
            }
        }
    }

    @InsteadOf("java.nio.file.Files.walkFileTree")
    public static Path files_walkFileTree(Path start, java.nio.file.FileVisitor<? super Path> visitor)
            throws IOException {
        if (foreign(start)) {
            return Files.walkFileTree(start, visitor);
        }
        return files_walkFileTree(start, java.util.Set.of(), Integer.MAX_VALUE, visitor);
    }

    @InsteadOf("java.nio.file.Files.walkFileTree")
    public static Path files_walkFileTree(
            Path start,
            java.util.Set<java.nio.file.FileVisitOption> options,
            int maxDepth,
            java.nio.file.FileVisitor<? super Path> visitor)
            throws IOException {
        if (foreign(start)) {
            return Files.walkFileTree(start, options, maxDepth, visitor);
        }
        visit(start, maxDepth, visitor);
        return start;
    }

    /** One entry of {@code walkFileTree}, as the JDK's walker visits it; what to do next. */
    private static java.nio.file.FileVisitResult visit(Path p, int depth, java.nio.file.FileVisitor<? super Path> v)
            throws IOException {
        Attributes a;
        try {
            a = attributes(path(p));
        } catch (IOException e) {
            return v.visitFileFailed(p, e);
        }
        if (!a.directory() || depth <= 0) {
            return v.visitFile(p, a);
        }
        java.nio.file.FileVisitResult r = v.preVisitDirectory(p, a);
        if (r != java.nio.file.FileVisitResult.CONTINUE) {
            return r == java.nio.file.FileVisitResult.SKIP_SUBTREE ? java.nio.file.FileVisitResult.CONTINUE : r;
        }
        IOException failed = null;
        for (Path x : files_list(p).toList()) {
            java.nio.file.FileVisitResult inner = visit(x, depth - 1, v);
            if (inner == java.nio.file.FileVisitResult.TERMINATE) {
                return inner;
            }
            if (inner == java.nio.file.FileVisitResult.SKIP_SIBLINGS) {
                break;
            }
        }
        return v.postVisitDirectory(p, failed);
    }

    private static final Op TEMP = Op.change("name a temporary file", "the names of temporary files");

    /** A temporary file's name: the same in every run (a counter, not the JDK's random number). */
    private static Path temp(Path dir, String prefix, String suffix) {
        Ctx c = ctx();
        Machine.of(c).share(c, TEMP); // Which thread gets which name goes by their order.
        int n = Machine.of(c).world.nextTemp++;
        return (dir == null ? Path.of(SystemRt.propertyNow("java.io.tmpdir", "/tmp")) : dir)
                .resolve((prefix == null ? "" : prefix) + (1000 + n) + (suffix == null ? ".tmp" : suffix));
    }

    @InsteadOf("java.nio.file.Files.createTempFile")
    public static Path files_createTempFile(
            String prefix, String suffix, java.nio.file.attribute.FileAttribute<?>... attrs) throws IOException {
        return files_createFile(temp(null, prefix, suffix), attrs);
    }

    @InsteadOf("java.nio.file.Files.createTempFile")
    public static Path files_createTempFile(
            Path dir, String prefix, String suffix, java.nio.file.attribute.FileAttribute<?>... attrs)
            throws IOException {
        if (foreign(dir)) {
            return Files.createTempFile(dir, prefix, suffix, attrs);
        }
        return files_createFile(temp(dir, prefix, suffix), attrs);
    }

    @InsteadOf("java.nio.file.Files.createTempDirectory")
    public static Path files_createTempDirectory(String prefix, java.nio.file.attribute.FileAttribute<?>... attrs)
            throws IOException {
        return files_createDirectory(temp(null, prefix, ""), attrs);
    }

    @InsteadOf("java.nio.file.Files.createTempDirectory")
    public static Path files_createTempDirectory(
            Path dir, String prefix, java.nio.file.attribute.FileAttribute<?>... attrs) throws IOException {
        if (foreign(dir)) {
            return Files.createTempDirectory(dir, prefix, attrs);
        }
        return files_createDirectory(temp(dir, prefix, ""), attrs);
    }

    @InsteadOf("java.nio.file.Files.copy")
    public static long files_copy(java.io.InputStream in, Path to, java.nio.file.CopyOption... options)
            throws IOException {
        if (foreign(to)) {
            return Files.copy(in, to, options);
        }
        byte[] data = in.readAllBytes();
        boolean replace = given(options).contains(java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Ctx c = ctx();
        if (replace) {
            disks(c).delete(c, path(to));
        }
        disks(c).writeAll(c, path(to), data, List.of(StandardOpenOption.CREATE_NEW));
        return data.length;
    }

    @InsteadOf("java.nio.file.Files.copy")
    public static long files_copy(Path from, java.io.OutputStream out) throws IOException {
        if (foreign(from)) {
            return Files.copy(from, out);
        }
        byte[] data = files_readAllBytes(from);
        out.write(data);
        return data.length;
    }
}
