package nz.rd.determino.world;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Worlds in files, so that a long start runs only once: {@link World#cached}. */
final class Cached {
    /** The most disk space for them. Beyond it, those not used for the longest are deleted. */
    private static final long MOST = 4_000_000_000L;
    /** While a world is made: the files that worlds were given, each with a digest of its contents. */
    private static final ThreadLocal<Map<String, String>> INPUTS = new ThreadLocal<>();

    private Cached() {}

    /** Notes that a world is given these files, a path or a class path. If they change, a kept world is out of date. */
    static void noteInput(String paths) {
        Map<String, String> inputs = INPUTS.get();
        if (inputs == null || paths == null) {
            return;
        }
        for (String p : Files.exists(Path.of(paths)) ? new String[] {paths} : paths.split(File.pathSeparator)) {
            if (!p.isEmpty()) {
                inputs.computeIfAbsent(Path.of(p).toAbsolutePath().toString(), Cached::contents);
            }
        }
    }

    static World world(String name, Supplier<World> make, Object... of) {
        Optional<Path> folder = folder();
        if (folder.isEmpty()) {
            return make.get();
        }
        Path where = folder.get();
        List<String> parts = new ArrayList<>(List.of("java", name, codeOf(World.class), codeOf(make.getClass()),
                Runtime.version().toString(), String.valueOf(System.getenv("JAVA_HOME")), System.getProperty("java.home")));
        Stream.of(of).map(String::valueOf).forEach(parts::add);
        String key = digest(parts);
        // Which files the function gives to worlds is known only once it has run. So the key leads to the list of files, and the
        // key with the contents of these to the world.
        Path list = where.resolve(key + ".files");
        try {
            create(where);
            if (Files.exists(list)) {
                Map<String, String> files = new TreeMap<>();
                Files.readAllLines(list).forEach(f -> files.put(f, contents(f)));
                Path file = file(where, key, files);
                if (Files.exists(file)) {
                    World world = World.load(file);
                    Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
                    files.keySet().forEach(Cached::noteInput);
                    return world;
                }
            }
            Map<String, String> outer = INPUTS.get(), files = new TreeMap<>();
            INPUTS.set(files);
            World world;
            try {
                world = make.get();
            } finally {
                INPUTS.set(outer);
            }
            if (outer != null) {
                outer.putAll(files);
            }
            world.requireNoCode();
            // One that changed meanwhile isn't kept: nobody knows which of its contents the world has.
            if (files.entrySet().stream().allMatch(f -> contents(f.getKey()).equals(f.getValue()))) {
                write(file(where, key, files), world::save);
                write(list, to -> Files.write(to, files.keySet()));
                evictOldest(where);
            }
            return world;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** DETERMINO_CACHE, or where the system has such files. Empty if DETERMINO_CACHE is "off". */
    private static Optional<Path> folder() {
        String setting = System.getenv("DETERMINO_CACHE");
        if (setting != null && !setting.isEmpty()) {
            return setting.equals("off") ? Optional.empty() : Optional.of(Path.of(setting));
        }
        String system = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        Path home = Path.of(System.getProperty("user.home"));
        if (system.startsWith("windows")) {
            String local = System.getenv("LOCALAPPDATA");
            return Optional.of((local == null ? home.resolve("AppData/Local") : Path.of(local)).resolve("determino"));
        }
        if (system.startsWith("mac")) {
            return Optional.of(home.resolve("Library/Caches/determino"));
        }
        String cache = System.getenv("XDG_CACHE_HOME");
        return Optional.of((cache == null || cache.isEmpty() ? home.resolve(".cache") : Path.of(cache)).resolve("determino"));
    }

    private static void create(Path where) throws IOException {
        if (Files.isDirectory(where)) {
            return;
        }
        if (where.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectories(where, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectories(where);
        }
    }

    private static Path file(Path where, String key, Map<String, String> files) {
        List<String> parts = new ArrayList<>(List.of(key));
        files.forEach((path, contents) -> parts.addAll(List.of(path, contents)));
        return where.resolve(digest(parts) + ".world");
    }

    private interface Writes {
        void to(Path file) throws IOException;
    }

    /** Writes a new file and then renames it, so that another process finds all of it or nothing. */
    private static void write(Path file, Writes writes) throws IOException {
        Path made = Files.createTempFile(file.getParent(), "new-", null);
        try {
            writes.to(made);
            Files.move(made, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(made);
        }
    }

    private static void evictOldest(Path where) throws IOException {
        record Entry(Path file, long time, long size) {}
        List<Entry> all = new ArrayList<>();
        try (Stream<Path> files = Files.list(where)) {
            for (Path f : files.filter(f -> f.toString().endsWith(".world")).toList()) {
                all.add(new Entry(f, Files.getLastModifiedTime(f).toMillis(), Files.size(f)));
            }
        }
        all.sort(Comparator.comparingLong(Entry::time).reversed());
        long total = 0;
        for (Entry e : all) {
            total += e.size();
            if (total > MOST) {
                Files.deleteIfExists(e.file());
            }
        }
    }

    /** Where the code of a class is, by its contents: that of the jar with determino, or else of the class's own file. */
    private static String codeOf(Class<?> c) {
        if (c == World.class && c.getProtectionDomain().getCodeSource() != null) {
            return contents(locationOf(c)) + System.getProperty("determino.library");
        }
        // A lambda's class is made while the program runs. It has the name of the class that it is written in.
        String name = c.getName().replaceFirst("\\$\\$Lambda.*", "");
        try (InputStream in = c.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
            return in == null ? name : digest(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String locationOf(Class<?> c) {
        try {
            return Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Of a file, or of all files in a directory with their names. A JDK is large, so its release, and the size and time of its
     * modules, stand for it.
     */
    private static String contents(String path) {
        Path at = Path.of(path);
        try {
            Path modules = at.resolve("lib/modules"), release = at.resolve("release");
            if (Files.isRegularFile(modules)) {
                String text = Files.isRegularFile(release) ? Files.readString(release) : "";
                return digest(List.of(text, Files.size(modules) + " " + Files.getLastModifiedTime(modules)));
            }
            if (Files.isDirectory(at)) {
                List<String> parts = new ArrayList<>();
                try (Stream<Path> files = Files.walk(at)) {
                    for (Path f : files.filter(Files::isRegularFile).sorted().toList()) {
                        parts.addAll(List.of(at.relativize(f).toString(), contents(f.toString())));
                    }
                }
                return digest(parts);
            }
            if (!Files.isRegularFile(at)) {
                return "none";
            }
            try (InputStream in = Files.newInputStream(at)) {
                return digest(in);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String digest(InputStream in) throws IOException {
        MessageDigest sha = sha();
        try (DigestInputStream all = new DigestInputStream(in, sha)) {
            all.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static String digest(List<String> parts) {
        MessageDigest sha = sha();
        for (String p : parts) {
            byte[] bytes = p.getBytes(StandardCharsets.UTF_8);
            sha.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
            sha.update(bytes);
        }
        return HexFormat.of().formatHex(sha.digest(), 0, 20);
    }
}
