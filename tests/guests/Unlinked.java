import java.io.InputStream;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/** Calls whose bootstrap method fails: whether a second call asks it again, and what is thrown then (JVMS 5.4.3.6). */
public class Unlinked {
    static String how;
    static int asked;

    /** Its name is as long as that of the JDK's class that lambdas are made with, and takes its place in the class file. */
    public static class ReplacedLambdaMetafactory {
        public static CallSite metafactory(MethodHandles.Lookup l, String name, MethodType type, MethodType a, MethodHandle b, MethodType c)
                throws Throwable {
            asked++;
            switch (how) {
                case "checked": throw new java.io.IOException("a checked one");
                case "unchecked": throw new IllegalStateException("an unchecked one", new RuntimeException("below"));
                case "without a message": throw new IllegalStateException();
                case "linkage": throw new NoSuchFieldError("one of linking");
                case "linkage with a cause": throw (Error) new IncompatibleClassChangeError("with a cause").initCause(new RuntimeException("the cause"));
                case "linkage without a message": throw new AbstractMethodError();
                case "bootstrap": throw new BootstrapMethodError("its own", new RuntimeException("the cause"));
                case "another error": throw new StackOverflowError("no room");
                case "null": return null;
                case "other type": return new ConstantCallSite(MethodHandles.constant(int.class, 1));
                case "then right":
                    if (asked == 1) throw new InternalError("once");
                    return new ConstantCallSite(MethodHandles.constant(Supplier.class, (Supplier<String>) () -> "right"));
                default: throw new AssertionError(how);
            }
        }
    }

    public static class Calls implements Runnable {
        public void run() {
            for (int i = 0; i < 3; i++) {
                try {
                    Supplier<String> s = () -> "one";
                    System.out.println("  " + s.get());
                } catch (Throwable t) {
                    tell(t);
                }
            }
            try {
                Supplier<String> s = () -> "another";
                System.out.println("  " + s.get());
            } catch (Throwable t) {
                tell(t);
            }
        }
    }

    static Throwable last;

    public static void tell(Throwable t) {
        System.out.println("  asked " + asked + (t == last ? ", the same object" : ""));
        last = t;
        String by = "  ";
        for (Throwable c = t; c != null; c = c.getCause()) {
            System.out.println(by + c.toString().replaceAll("@[0-9a-f]+", "@..."));
            for (StackTraceElement e : c.getStackTrace()) {
                if (e.getClassName().startsWith("Unlinked")) {
                    System.out.println(by + "  at " + e.getMethodName() + ":" + e.getLineNumber());
                }
            }
            by += "  ";
        }
    }

    static Class<?> patched() throws Exception {
        byte[] b;
        try (InputStream in = Unlinked.class.getResourceAsStream("Unlinked$Calls.class")) {
            b = in.readAllBytes();
        }
        String all = new String(b, StandardCharsets.ISO_8859_1);
        String was = "java/lang/invoke/LambdaMetafactory";
        all = all.replace(was, ReplacedLambdaMetafactory.class.getName());
        byte[] now = all.getBytes(StandardCharsets.ISO_8859_1);
        return new ClassLoader(Unlinked.class.getClassLoader()) {
            Class<?> defines() { return defineClass("Unlinked$Calls", now, 0, now.length); }
        }.defines();
    }

    public static void main(String[] args) throws Exception {
        for (String h : new String[] {"checked", "unchecked", "without a message", "linkage", "linkage with a cause",
            "linkage without a message", "bootstrap", "another error", "null", "other type", "then right"}) {
            how = h;
            asked = 0;
            System.out.println(h);
            ((Runnable) patched().getDeclaredConstructor().newInstance()).run();
        }
    }
}
