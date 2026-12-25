package nz.rd.determino;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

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

    /** A loader of the classes in these directories and jars, separated as a class path. Nothing is run from it: it only finds files. */
    static ClassLoader classPath(String paths) {
        List<URL> urls = new ArrayList<>();
        for (String p : paths.split(File.pathSeparator)) {
            if (!p.isEmpty()) {
                try {
                    urls.add(Path.of(p).toUri().toURL());
                } catch (MalformedURLException e) {
                    throw new IllegalArgumentException("no place for classes: " + p, e);
                }
            }
        }
        return new URLClassLoader(urls.toArray(URL[]::new), null);
    }

    /** The file {@code a/B.class} of one of the program's own classes, or null: there is none, or it is the JDK's. */
    byte[] file(String name) {
        URL at = classes.getResource(name);
        if (at == null || at.getProtocol().equals("jrt")) {
            return null;
        }
        try (InputStream in = at.openStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Whether this class comes from where the program's own does: the same directory or jar. */
    boolean own(String className) {
        String name = className.replace('.', '/') + ".class", program = entry.substring(0, entry.indexOf('#')) + ".class";
        URL at = classes.getResource(name), mine = classes.getResource(program);
        return at != null && mine != null && at.toString().endsWith(name) && mine.toString().equals(at.toString().substring(0, at.toString().length() - name.length()) + program);
    }

    byte[] classFile(String className) {
        return file(className.replace('.', '/') + ".class");
    }
}
