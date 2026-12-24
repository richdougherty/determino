package nz.rd.determino.internal.sandbox;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import nz.rd.determino.internal.engine.SystemProperties;

/**
 * The run's class path as the JVM has it: the directories and jars a {@code file:} URL may name as one of the
 * program's own resources, which the class loader reads from the host's disk. Every URLClassLoader's in the
 * program's loader chain, the application class path, and the jars their manifests name ({@code Class-Path}, as the
 * JVM follows it). A file URL naming anything else is a file of the run's disk ({@link FileUrls}).
 */
final class ClassPath {
    private ClassPath() {}

    /** Weakly, by loader: a sandbox's loader, and the classes it holds, go when the sandbox does. */
    private static final Map<ClassLoader, Set<Path>> ENTRIES = new java.util.WeakHashMap<>();

    /** Whether {@code file} is a directory or jar the program's classes load from, or lies under one of them. */
    static synchronized boolean holds(ClassLoader source, Path file) {
        for (Path entry : ENTRIES.computeIfAbsent(source, ClassPath::entries)) {
            if (file.startsWith(entry)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code url} is in a jar that isn't on the class path and says it is an agent's: the JVM adds the jar of each
     * agent to the application class loader's.
     */
    static boolean isAgents(ClassLoader source, URL url) {
        if (!url.getProtocol().equals("jar")) {
            return false;
        }
        Path path = jarOf(url);
        if (path == null || holds(source, path)) {
            return false;
        }
        try (JarFile jar = new JarFile(path.toFile())) {
            Manifest manifest = jar.getManifest();
            return manifest != null
                    && (manifest.getMainAttributes().getValue("Agent-Class") != null
                            || manifest.getMainAttributes().getValue("Premain-Class") != null);
        } catch (IOException e) {
            return false;
        }
    }

    /** What the class path has at a path of the host's: a file, or a directory. */
    record Entry(Path at, boolean directory, boolean way, long length, Tree tree) {
        /** A file's contents: not to be changed. */
        byte[] contents() {
            return tree.contents(at);
        }
    }

    /**
     * The class path's directories and jars, and what is in them, as the host has them: each looked up once in this JVM, so
     * a search's runs find the same.
     */
    static final class Tree {
        private final Set<Path> entries;
        private final Map<String, java.util.Optional<Entry>> found = new java.util.concurrent.ConcurrentHashMap<>();
        private final Map<String, java.util.List<String>> names = new java.util.concurrent.ConcurrentHashMap<>();
        private final Map<Path, java.lang.ref.SoftReference<byte[]>> contents =
                new java.util.concurrent.ConcurrentHashMap<>();

        private Tree(Set<Path> entries) {
            this.entries = entries;
        }

        /** What the class path has at {@code path}, absolute and normal; null if nothing. */
        Entry entry(String path) {
            return found.computeIfAbsent(path, p -> java.util.Optional.ofNullable(look(p)))
                    .orElse(null);
        }

        private Entry look(String path) {
            Path p;
            try {
                p = RunFileSystem.hostFile(path);
            } catch (java.nio.file.InvalidPathException e) {
                return null;
            }
            if (p == null) { // Windows: above the drives, or no path to a file of the class path's.
                return path.equals("/") && !entries.isEmpty() ? new Entry(null, true, true, 0, this) : null;
            }
            for (Path e : entries) {
                if (p.startsWith(e)) {
                    return hidden(() -> {
                        File f = p.toFile();
                        return f.isDirectory()
                                ? new Entry(p, true, false, 0, this)
                                : f.isFile() ? new Entry(p, false, false, f.length(), this) : null;
                    });
                }
            }
            for (Path e : entries) {
                if (e.startsWith(p) && hidden(() -> e.toFile().exists())) {
                    return new Entry(p, true, true, 0, this);
                }
            }
            return null;
        }

        /** The names the class path has in the directory {@code path}, but for the ways to it. */
        java.util.List<String> names(String path) {
            return names.computeIfAbsent(path, d -> {
                Set<String> in = new java.util.TreeSet<>();
                Path dir = RunFileSystem.hostFile(d);
                if (dir == null) {
                    return java.util.List.of();
                }
                for (Path e : entries) {
                    if (dir.equals(e.getParent())) {
                        in.add(e.getFileName().toString());
                    }
                }
                Entry entry = entry(d);
                if (entry != null && !entry.way()) {
                    String[] list = hidden(() -> dir.toFile().list());
                    if (list != null) {
                        in.addAll(java.util.List.of(list));
                    }
                }
                return java.util.List.copyOf(in);
            });
        }

        private byte[] contents(Path file) {
            java.lang.ref.SoftReference<byte[]> known = contents.get(file);
            byte[] b = known == null ? null : known.get();
            if (b == null) {
                b = hidden(() -> {
                    try {
                        return java.nio.file.Files.readAllBytes(file);
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException("reading " + file + " of the class path", e);
                    }
                });
                contents.put(file, new java.lang.ref.SoftReference<>(b));
            }
            return b;
        }

        /** determino's own reading: no part of the run. */
        private static <T> T hidden(java.util.function.Supplier<T> read) {
            boolean hidden = HostRt.ioHidden();
            try {
                return read.get();
            } finally {
                HostRt.ioShown(hidden);
            }
        }
    }

    /** Weakly, as {@link #ENTRIES}. */
    private static final Map<ClassLoader, Tree> TREES = new java.util.WeakHashMap<>();

    static synchronized Tree tree(ClassLoader source) {
        return TREES.computeIfAbsent(source, s -> new Tree(ENTRIES.computeIfAbsent(s, ClassPath::entries)));
    }

    private static Set<Path> entries(ClassLoader source) {
        Set<Path> entries = new HashSet<>();
        Deque<Path> jars = new ArrayDeque<>();
        for (ClassLoader l = source; l != null; l = l.getParent()) {
            if (l instanceof URLClassLoader u) {
                for (URL url : u.getURLs()) {
                    add(url, entries, jars);
                }
            }
        }
        // Launched with a jar (java -jar app.jar, a build tool's own booter), that jar is the application class
        // path's first entry, and the one whose manifest names the rest: sun.java.command begins with it.
        String command = SystemProperties.text("sun.java.command");
        if (command != null) {
            String jar = launchedJar(command);
            if (jar != null) {
                add(fileUrl(jar), entries, jars);
            }
        }
        String classPath = SystemProperties.text("java.class.path");
        if (classPath != null) {
            for (String entry : classPath.split(File.pathSeparator)) {
                if (!entry.isEmpty()) {
                    add(fileUrl(entry), entries, jars);
                }
            }
        }
        while (!jars.isEmpty()) {
            jarManifestClassPath(jars.poll(), entries, jars);
        }
        return entries;
    }

    /**
     * The jar {@code sun.java.command} begins with, or null if it begins with a class. The command is the jar's path
     * and its arguments joined with spaces, and the path may have spaces of its own ({@code /Volumes/My Shared
     * Files/app.jar}): the shortest prefix ending {@code .jar} that is a file, or failing that the first word if it
     * ends {@code .jar}.
     */
    static String launchedJar(String command) {
        String c = command.strip();
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("\\.jar(?=\\s|$)").matcher(c);
        while (m.find()) {
            String jar = c.substring(0, m.end());
            if (new File(jar).isFile()) {
                return jar;
            }
        }
        String first = c.split("\\s+")[0];
        return first.endsWith(".jar") ? first : null;
    }

    /** {@code path}, as the class path gives it: a directory or a jar file, absolute and normal. */
    private static URL fileUrl(String path) {
        try {
            return Path.of(path).toAbsolutePath().normalize().toUri().toURL();
        } catch (java.io.UncheckedIOException | IllegalArgumentException | java.net.MalformedURLException e) {
            return null; // Not a path this system takes: no class comes from it either.
        }
    }

    private static void add(URL url, Set<Path> entries, Deque<Path> jars) {
        if (url == null || !url.getProtocol().equals("file")) {
            return;
        }
        try {
            Path path = Path.of(url.toURI()).toAbsolutePath().normalize();
            entries.add(path);
            String name = path.getFileName().toString();
            if (name.endsWith(".jar") || name.endsWith(".zip")) {
                jars.add(path);
            }
        } catch (URISyntaxException | IllegalArgumentException e) {
            // Not a file URL a path comes from: skipped.
        }
    }

    /** The jars the manifest of {@code jar} names, relative to it, each followed for its own. */
    private static void jarManifestClassPath(Path jar, Set<Path> entries, Deque<Path> jars) {
        try (JarFile j = new JarFile(jar.toFile())) {
            Manifest manifest = j.getManifest();
            if (manifest == null) {
                return;
            }
            String named = manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            if (named == null) {
                return;
            }
            URL base = jar.toUri().toURL();
            for (String item : named.split("\\s+")) {
                if (!item.isEmpty()) {
                    add(new URL(base, item), entries, jars);
                }
            }
        } catch (IOException e) {
            // A jar that doesn't open (not a jar, or gone): nothing of it loads either.
        }
    }

    /**
     * The jar of a {@code jar:} URL: null if the URL names no file of a kind a class path has. The URL's path is a
     * {@code file:} URL's and is escaped: {@code jar:file:/My%20Files/a.jar!/x} is the jar {@code /My Files/a.jar}.
     */
    static Path jarOf(URL u) {
        String path = u.getPath();
        int bang = path.indexOf('!');
        if (!path.startsWith("file:") || bang < 0) {
            return null;
        }
        return fileOfUrlPath(path.substring("file:".length(), bang));
    }

    /**
     * The file a {@code file:} URL's path names, absolute and normal, as the JDK's own file URL handler reads it: its
     * {@code %xx} escapes decoded and any other character taken as it is, so a space the URL didn't escape too. Null
     * if it names no file this system takes.
     */
    static Path fileOfUrlPath(String path) {
        try {
            // URLDecoder would make a '+' a space; in a URL's path it is a '+'.
            String decoded = URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
            return Path.of(decoded).toAbsolutePath().normalize();
        } catch (IllegalArgumentException e) { // A malformed escape, or a path this system doesn't take.
            return null;
        }
    }
}
