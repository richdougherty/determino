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
 * Where class files come from: the program's directories first, then the running JDK's own image (jrt:/), read and
 * never copied. A parsed class is not changed by a run, so it is kept for all runs.
 */
public final class ClassSource {
    private static final FileSystem JRT = FileSystems.getFileSystem(URI.create("jrt:/"));
    private static final Map<String, ClassNode> JDK = new ConcurrentHashMap<>();
    private static final ClassNode NONE = new ClassNode();

    private final List<Path> dirs = new ArrayList<>();
    private final Map<String, ClassNode> own = new ConcurrentHashMap<>();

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
        ClassNode n = own.computeIfAbsent(name, k -> {
            for (Path d : dirs) {
                Path f = d.resolve(k + ".class");
                if (Files.isRegularFile(f)) {
                    return parse(f);
                }
            }
            byte[] file = k.startsWith(GUEST) ? null : files.apply(k + ".class");
            if (file != null) {
                ClassNode read = new ClassNode();
                new ClassReader(file).accept(read, ClassReader.SKIP_FRAMES);
                return read;
            }
            return k.startsWith(GUEST) ? ownService(k) : NONE;
        });
        if (n != NONE) {
            return n;
        }
        n = JDK.computeIfAbsent(name, ClassSource::fromJdk);
        return n == NONE ? null : n;
    }

    /** The referee's own services to programs (nz.rd.determino.guest): their class files are the referee's. */
    private static final String GUEST = "nz/rd/determino/guest/";

    private static ClassNode ownService(String name) {
        try (java.io.InputStream in = ClassSource.class.getResourceAsStream("/" + name + ".class")) {
            if (in == null) {
                return NONE;
            }
            ClassNode n = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_FRAMES);
            return n;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Where a class is, as a JVM's messages say it: "module java.base of loader 'bootstrap'" for one of the JDK's,
     * "unnamed module of loader 'app'" for the program's and the referee's services to it. The JDK's classes are read
     * from the image of the JDK this runs on, so which module a class is in and which loader has that module are
     * that JDK's own answers.
     */
    public String whereIs(String name) {
        if (find(name) == null || own.get(name) != NONE) {
            return "unnamed module of loader 'app'";
        }
        int slash = name.lastIndexOf('/');
        String pkg = slash < 0 ? "" : name.substring(0, slash).replace('/', '.');
        return ModuleLayer.boot().modules().stream().filter(m -> m.getPackages().contains(pkg)).findFirst().map(m -> {
            ClassLoader loader = m.getClassLoader();
            return "module " + m.getName() + " of loader '" + (loader == null ? "bootstrap" : loader.getName()) + "'";
        }).orElse("unnamed module of loader 'app'");
    }

    private static ClassNode fromJdk(String name) {
        Path f = JRT.getPath("modules", "java.base", name + ".class");
        if (!Files.isRegularFile(f)) {
            int slash = name.lastIndexOf('/');
            Path pkg = JRT.getPath("packages", slash < 0 ? "" : name.substring(0, slash).replace('/', '.'));
            f = null;
            if (slash >= 0 && Files.isDirectory(pkg)) {
                try (Stream<Path> modules = Files.list(pkg)) {
                    for (Path m : (Iterable<Path>) modules::iterator) {
                        Path c = JRT.getPath("modules", m.getFileName().toString(), name + ".class");
                        if (Files.isRegularFile(c)) {
                            f = c;
                            break;
                        }
                    }
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        return f == null ? NONE : parse(f);
    }

    private static ClassNode parse(Path f) {
        try {
            ClassNode n = new ClassNode();
            new ClassReader(Files.readAllBytes(f)).accept(n, ClassReader.SKIP_FRAMES);
            return n;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
