package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.tools.ToolProvider;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A program with a field of a class that isn't there, as a library built for an optional one has. */
class AbsentTypesTest {
    private static final String PROGRAM =
            """
            public class Program {
                static class Library {}
                static class Uses {
                    static Library shared;
                    static int uses;
                    Library library;
                    Library[] all;
                    int n = 1;
                    Uses next;

                    Library library() {
                        return library;
                    }

                    void forget() {
                        library = null;
                        shared = null;
                        all = null;
                    }
                }

                /** The same, in a class loader of the program's own, which hasn't that class either. */
                public static String plugin() throws Exception {
                    java.net.URL[] urls = {Program.class.getResource("Program.class").toURI().resolve(".").toURL()};
                    Class<?> own = new java.net.URLClassLoader(urls, null).loadClass("Program");
                    return own.getMethod("run").invoke(null) + " " + (own != Program.class);
                }

                /** All of a class's fields need all their types. */
                public static String reflection() throws Exception {
                    String s = "";
                    try {
                        s += Uses.class.getDeclaredFields().length;
                    } catch (NoClassDefFoundError e) {
                        s += e.getMessage();
                    }
                    try {
                        s += " " + Uses.class.getDeclaredField("n");
                    } catch (NoClassDefFoundError e) {
                        s += " " + e.getMessage();
                    }
                    return s + " " + Uses.class.getFields().length;
                }

                static class Part {}
                static class Whole {
                    public Part part;
                }

                /** A loader that shows no class files: a field's class is that class all the same. */
                public static String inMemory() throws Exception {
                    ClassLoader memory = new ClassLoader(null) {
                        @Override
                        protected Class<?> findClass(String name) throws ClassNotFoundException {
                            try (java.io.InputStream in = Program.class.getResourceAsStream(name + ".bytes")) {
                                byte[] file = in.readAllBytes();
                                return defineClass(name, file, 0, file.length);
                            } catch (java.io.IOException e) {
                                throw new ClassNotFoundException(name);
                            }
                        }
                    };
                    return memory.loadClass("Program$Whole").getDeclaredField("part").getType().getName();
                }

                public static String run() throws Exception {
                    Uses u = new Uses();
                    Thread t = new Thread(() -> {
                        u.n += 2;
                        Uses.uses++;
                        u.next = new Uses();
                    });
                    t.start();
                    t.join();
                    u.forget();
                    System.gc();
                    return u.n + " " + Uses.uses + " " + (u.next != null) + " " + (u.library() == null)
                            + " " + (Uses.shared == null) + " " + (u.all == null);
                }
            }
            """;

    /** Compiled, without the library's class, and with two classes under another name. */
    private static void compile(Path dir) throws Exception {
        Path source = dir.resolve("Program.java");
        Files.writeString(source, PROGRAM);
        assertEquals(
                0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", dir.toString(), source.toString()));
        Files.delete(dir.resolve("Program$Library.class"));
        for (String name : new String[] {"Program$Part", "Program$Whole"}) {
            Files.move(dir.resolve(name + ".class"), dir.resolve(name + ".bytes"));
        }
    }

    /** The method's answer, the same on the JVM and in a run under each model. */
    private void same(Path dir, String expected, String method) throws Exception {
        compile(dir);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {dir.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> program = loader.loadClass("Program");
            assertEquals(expected, program.getMethod(method).invoke(null));
            for (MemoryModel m : MemoryModel.values()) {
                assertEquals(
                        expected,
                        Scenario.of(program, method).memoryModel(m).run(Oracle.usual()).label(),
                        m.name());
            }
        }
    }

    @Test
    @Tag("reproducer")
    void itsOtherFieldsAreUsedAsEver(@TempDir Path dir) throws Exception {
        same(dir, "3 1 true true true true", "run");
    }

    @Test
    @Tag("reproducer")
    void inAClassLoaderOfTheProgramsOwn(@TempDir Path dir) throws Exception {
        same(dir, "3 1 true true true true true", "plugin");
    }

    @Test
    @Tag("reproducer")
    void reflectionFailsAsOnAJvm(@TempDir Path dir) throws Exception {
        same(dir, "Program$Library Program$Library 0", "reflection");
    }

    @Test
    @Tag("reproducer")
    void aClassMadeInMemoryIsNotTakenToBeAbsent(@TempDir Path dir) throws Exception {
        same(dir, "Program$Part", "inMemory");
    }
}
