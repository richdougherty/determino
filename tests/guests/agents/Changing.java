import java.lang.instrument.ClassDefinition;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/** Classes that an agent changes as they load, and again later. */
public class Changing {
    static final Instrumentation in = Teller.in;

    static class Said {
        static String say() {
            return "plain words";
        }
    }

    static class Wrong {
        static int three = 3;
    }

    interface Step {
        void go() throws Exception;
    }

    static void tries(String what, Step step) {
        try {
            step.go();
            System.out.println(what + ": done");
        } catch (Throwable t) {
            System.out.println(what + ": " + t);
        }
    }

    static byte[] version(String name) throws Exception {
        return Files.readAllBytes(Path.of(System.getProperty("versions"), name, "Kept.class"));
    }

    static void becomes(String version) throws Exception {
        in.redefineClasses(new ClassDefinition(Kept.class, version(version)));
    }

    public static void main(String[] args) throws Exception {
        System.out.println(Said.say() + ", " + Wrong.three);
        in.retransformClasses(Said.class);
        System.out.println(Said.say());

        System.out.println(Kept.who() + " " + Kept.count);
        for (String v : List.of("method-more", "method-less", "field-more", "other-super", "interface-more", "class-final", "method-public")) {
            tries(v, () -> becomes(v));
        }
        Kept kept = new Kept();
        Method method = Kept.class.getDeclaredMethod("who");
        Supplier<String> reference = Kept::who;
        Kept.count = 8;
        // The call that is under way ends as it began, but what it calls is new.
        System.out.println(Kept.slow(() -> tries("new", () -> becomes("new"))));
        System.out.println(Kept.slow(() -> { }) + " | " + kept.it() + " | " + method.invoke(null) + " | " + reference.get()
            + " | " + Kept.count + " | " + kept);
        // Many threads have calls of the old version under way.
        Thread[] all = new Thread[2];
        for (int i = 0; i < all.length; i++) {
            all[i] = new Thread(Kept::waits);
            all[i].start();
        }
        while (Kept.waiting.get() < all.length) {
            Thread.onSpinWait();
        }
        becomes("old");
        Kept.goes = true;
        for (Thread t : all) {
            t.join();
        }
        System.out.println(Kept.ended.get() + " " + Kept.who());

        tries("no class", () -> in.redefineClasses(new ClassDefinition(Kept.class, new byte[10])));
        tries("a class cut off", () -> {
            byte[] whole = version("new");
            in.redefineClasses(new ClassDefinition(Kept.class, Arrays.copyOf(whole, whole.length - 1)));
        });
        tries("another class", () -> in.redefineClasses(
            new ClassDefinition(Kept.class, Said.class.getResourceAsStream("Changing$Said.class").readAllBytes())));
        tries("an array", () -> in.retransformClasses(int[].class));
        System.out.println(in.isModifiableClass(int.class) + " " + in.isModifiableClass(String.class) + " "
            + in.isModifiableClass(Said.class));
        System.out.println(in.getObjectSize(new int[10]) + " " + in.getObjectSize(new Object()));
        System.out.println(Arrays.asList(in.getAllLoadedClasses()).containsAll(List.of(Kept.class, String.class, Said.class)));
        ClassFileTransformer t = new Teller.Telling("third");
        in.addTransformer(t);
        System.out.println(in.removeTransformer(t) + " " + in.removeTransformer(t));

        System.out.println(Changing.class.getClassLoader().getParent().getClass().getSimpleName());
        in.appendToBootstrapClassLoaderSearch(new java.util.jar.JarFile(System.getProperty("versions") + "/boot.jar"));
        System.out.println(Class.forName("beside.Boot").getMethod("say").invoke(null) + " "
            + Class.forName("beside.Boot").getClassLoader());
    }
}
