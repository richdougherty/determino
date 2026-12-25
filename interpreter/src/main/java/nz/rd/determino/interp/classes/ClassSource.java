package nz.rd.determino.interp.classes;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/**
 * Where class files come from: the running JDK's own image (jrt:/), read and never copied, for the JDK's classes, and
 * the program's directories for all others. A parsed class is not changed by a run, so it is kept for all runs.
 */
public final class ClassSource {
    private static final FileSystem JRT = FileSystems.getFileSystem(URI.create("jrt:/"));
    private static final Map<String, ClassNode> JDK = new ConcurrentHashMap<>();
    private static final Map<String, ClassFile> JDK_FILES = new ConcurrentHashMap<>();
    private static final Map<String, java.util.Optional<Path>> PATHS = new ConcurrentHashMap<>();
    private static final ClassNode NONE = new ClassNode();

    private final List<Path> dirs = new ArrayList<>();
    private final Map<String, ClassNode> own = new ConcurrentHashMap<>();
    private final Map<String, ClassFile> ownFiles = new ConcurrentHashMap<>();

    public ClassSource(Path... dirs) {
        this.dirs.addAll(List.of(dirs));
    }

    /** The program's classes by a function from a file's name ({@code a/B.class}) to its bytes, or null: what a class loader finds, say. */
    public ClassSource(java.util.function.Function<String, byte[]> files) {
        this.files = files;
    }

    private java.util.function.Function<String, byte[]> files = f -> null;

    /** The class of this internal name ({@code java/lang/String}), or null. */
    public ClassNode find(String name) {
        ClassNode n = own.computeIfAbsent(name, k -> parse(ownFile(k)));
        if (n != NONE) {
            return n;
        }
        return ofJdk(name);
    }

    /** The class's file as it is, or null if there is no such class. */
    public ClassFile file(String name) {
        boolean jdks = isJdks(name);
        return jdks || find(name) != null ? (jdks ? JDK_FILES : ownFiles).computeIfAbsent(name, k -> new ClassFile(jdks ? read(jdkPath(k)) : ownFile(k))) : null;
    }

    /** The program's files of this name (a class's, or a resource), by where each is found: the first directory's first. */
    public Map<Integer, byte[]> resources(String name) {
        Map<Integer, byte[]> all = new java.util.TreeMap<>();
        for (int i = 0; i < dirs.size(); i++) {
            Path f = dirs.get(i).resolve(name).normalize();
            if (f.startsWith(dirs.get(i).normalize()) && Files.isRegularFile(f)) {
                all.put(i, read(f));
            }
        }
        byte[] found = files.apply(name);
        if (found != null) {
            all.put(dirs.size(), found);
        }
        return all;
    }

    /** Whether the program comes with a directory of this name. */
    public boolean hasDirectory(String name) {
        return dirs.stream().anyMatch(d -> Files.isDirectory(d.resolve(name)));
    }

    private byte[] ownFile(String name) {
        if (name.startsWith(GUEST)) {
            return ownService(name);
        }
        if (jdkPath(name) != null) {
            return null; // as in a JVM: a class whose package a module of the JDK has is looked for there and nowhere else
        }
        for (Path d : dirs) {
            Path f = d.resolve(name + ".class");
            if (Files.isRegularFile(f)) {
                return read(f);
            }
        }
        return files.apply(name + ".class");
    }

    /** The referee's own services to programs (nz.rd.determino.guest): their class files are the referee's. */
    private static final String GUEST = "nz/rd/determino/guest/";

    private static byte[] ownService(String name) {
        try (java.io.InputStream in = ClassSource.class.getResourceAsStream("/" + name + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The JDK whose classes are stepped, by its feature number (21, 25): the one the machine itself runs on, as its
     * image is the one read. Asked where a JVM of a later JDK does something another way than one of JDK 21, each
     * with what was seen and in which JDK; the JDKs between the two were not looked at.
     */
    public int jdk() {
        return Runtime.version().feature();
    }

    /** Whether the class is one of the JDK's, and not the program's or the referee's service to it. */
    public boolean isJdks(String name) {
        return find(name) != null && own.get(name) == NONE;
    }

    /** Whether the JDK stepped has the class: some are only in a Mac's, or in one for Windows. */
    public static boolean jdkHas(String name) {
        return jdkPath(name) != null;
    }

    /** The class as {@link #find} gives it, of the JDK's and nowhere else. */
    public static ClassNode ofJdk(String name) {
        ClassNode n = JDK.computeIfAbsent(name, k -> parse(read(jdkPath(k))));
        return n == NONE ? null : n;
    }

    /** The module that has a class of the JDK's. */
    public String module(String name) {
        return jdkPath(name).getName(1).toString();
    }

    /** The module of the JDK's that has this package ("java/util"), or null. */
    public String moduleOfPackage(String name) {
        Path pkg = JRT.getPath("packages", name.replace('/', '.'));
        if (!Files.isDirectory(pkg)) {
            return null;
        }
        // A module that has only packages under this one is listed too.
        try (Stream<Path> modules = Files.list(pkg)) {
            return modules.map(m -> m.getFileName().toString())
                    .filter(m -> ModuleLayer.boot().findModule(m).filter(x -> x.getPackages().contains(name.replace('/', '.'))).isPresent()).findFirst().orElse(null);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The version of the module that has a class of the JDK's. */
    public String version(String name) {
        return ModuleLayer.boot().findModule(module(name)).flatMap(m -> m.getDescriptor().rawVersion()).orElse(null);
    }

    /** The class loader that has a class, as a JVM names it: "bootstrap", "platform" or "app". */
    public String loader(String name) {
        if (!isJdks(name)) {
            return "app";
        }
        java.util.Optional<Module> module = ModuleLayer.boot().findModule(module(name));
        ClassLoader loader = module.isPresent() ? module.get().getClassLoader() : ClassLoader.getSystemClassLoader();
        return loader == null ? "bootstrap" : loader.getName();
    }

    /**
     * Where a class is, as a JVM's messages say it: "module java.base of loader 'bootstrap'" for one of the JDK's,
     * "unnamed module of loader 'app'" for the program's and the referee's services to it. The JDK's classes are read
     * from the image of the JDK this runs on, so which module a class is in and which loader has that module are
     * that JDK's own answers.
     */
    public String whereIs(String name) {
        return isJdks(name) ? "module " + module(name) + " of loader '" + loader(name) + "'" : "unnamed module of loader 'app'";
    }

    /** A file of one of the JDK's modules, a class or a resource, from the JDK's image; or null. */
    public byte[] inModule(String module, String file) {
        Path f = JRT.getPath("modules", module, file);
        return Files.isRegularFile(f) ? read(f) : null;
    }

    /** Where the JDK's image has the class, or null: under /modules, by module. */
    private static Path jdkPath(String name) {
        return PATHS.computeIfAbsent(name, ClassSource::findInJdk).orElse(null);
    }

    private static java.util.Optional<Path> findInJdk(String name) {
        Path f = JRT.getPath("modules", "java.base", name + ".class");
        if (Files.isRegularFile(f)) {
            return java.util.Optional.of(f);
        }
        int slash = name.lastIndexOf('/');
        Path pkg = JRT.getPath("packages", slash < 0 ? "" : name.substring(0, slash).replace('/', '.'));
        if (slash >= 0 && Files.isDirectory(pkg)) {
            try (Stream<Path> modules = Files.list(pkg)) {
                return modules.map(m -> JRT.getPath("modules", m.getFileName().toString(), name + ".class")).filter(Files::isRegularFile).findFirst();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return java.util.Optional.empty();
    }

    private static byte[] read(Path f) {
        try {
            return f == null ? null : Files.readAllBytes(f);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ClassNode parse(byte[] file) {
        if (file == null) {
            return NONE;
        }
        ClassNode n = new ClassNode();
        new ClassReader(file).accept(n, ClassReader.SKIP_FRAMES);
        return n;
    }
}
