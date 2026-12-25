package nz.rd.determino;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;

/**
 * Where a program's code is: a static method, as {@code a/B#method} or, with parameters, {@code a/B#method(I)V}; what it is
 * given; and what finds its classes.
 */
record Code(String entry, List<Object> arguments, ClassLoader classes) {

    /** {@code TillTest::pays}, as a person writes it. */
    String name() {
        return entry.substring(entry.lastIndexOf('/') + 1).replace("#", "::");
    }

    /** The compiler makes a lambda a method of the class it stands in. */
    static Code of(Program program) {
        SerializedLambda code;
        try {
            Method m = program.getClass().getDeclaredMethod("writeReplace");
            m.setAccessible(true);
            code = (SerializedLambda) m.invoke(program);
        } catch (ReflectiveOperationException | ClassCastException e) {
            throw new IllegalArgumentException("a program is a lambda or a method reference, not " + program.getClass(), e);
        }
        List<Object> given = new ArrayList<>();
        for (int i = 0; i < code.getCapturedArgCount(); i++) {
            Object v = code.getCapturedArg(i);
            if (v != null && !(v instanceof String) && !(v instanceof Boolean) && !(v instanceof Character)
                    && !(v instanceof Number && v.getClass().getName().startsWith("java.lang."))) {
                throw new IllegalArgumentException("a program can use numbers, characters, booleans and Strings from around it, and this one uses "
                        + (i == 0 && v.getClass().getName().equals(code.getCapturingClass().replace('/', '.')) ? "the test itself (this)" : "a " + v.getClass().getName())
                        + ": make what it needs inside it");
            }
            given.add(v);
        }
        return new Code(code.getImplClass() + "#" + code.getImplMethodName() + (given.isEmpty() ? "" : code.getImplMethodSignature()),
                java.util.Collections.unmodifiableList(given), program.getClass().getClassLoader());
    }

    /** Finds the classes in these directories and jars, separated as a class path, and keeps none of the jars open. Nothing is run from it. */
    static ClassLoader classPath(String paths) {
        List<Path> places = java.util.Arrays.stream(paths.split(File.pathSeparator)).filter(p -> !p.isEmpty()).map(Path::of).toList();
        return new ClassLoader(null) {
            @Override
            protected URL findResource(String name) {
                try {
                    for (Path p : places) {
                        if (Files.isRegularFile(p)) {
                            try (JarFile jar = new JarFile(p.toFile())) {
                                if (jar.getEntry(name) != null) {
                                    return URI.create("jar:" + p.toUri() + "!/" + name).toURL();
                                }
                            }
                        } else if (Files.isRegularFile(p.resolve(name))) {
                            return p.resolve(name).toUri().toURL();
                        }
                    }
                    return null;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }

    /** The file {@code a/B.class} of one of the program's own classes, or null: there is none, or it is the JDK's. */
    byte[] file(String name) {
        URL at = classes.getResource(name);
        if (at == null || at.getProtocol().equals("jrt")) {
            return null;
        }
        try {
            URLConnection from = at.openConnection();
            from.setUseCaches(false); // else the jar stays open after the run
            try (InputStream in = from.getInputStream()) {
                return in.readAllBytes();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Whether this class is the project's own, and no library's: it comes from a directory, or from the same jar as the program. */
    boolean own(String className) {
        String name = className.replace('.', '/') + ".class", program = entry.substring(0, entry.indexOf('#')) + ".class";
        URL at = classes.getResource(name), mine = classes.getResource(program);
        return at != null && mine != null && (at.getProtocol().equals("file") || at.toString().endsWith(name) && mine.toString().equals(at.toString().substring(0, at.toString().length() - name.length()) + program));
    }

    byte[] classFile(String className) {
        return file(className.replace('.', '/') + ".class");
    }
}
