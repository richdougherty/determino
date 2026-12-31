import java.net.URL;
import java.net.URLClassLoader;

/// A class that a loader refuses is asked for once for each class whose file names it. After that the same error comes anew.
public class AskedOnce implements Runnable {
    static class Absent { static void run() {} }
    sealed interface Some permits There, Absent2 {}
    record There() implements Some {}
    record Absent2() implements Some {}
    static class Base { }
    static class Heir extends Base { }

    interface Try { Object go() throws Throwable; }

    static void tries(String what, Try t) {
        for (int i = 0; i < 2; i++) {
            try {
                System.out.println(what + ": " + t.go());
            } catch (Throwable e) {
                Throwable c = e.getCause();
                System.out.println(what + ": " + e + " because of " + c + (c == null ? "" : " from " + c.getStackTrace()[0].getMethodName()));
            }
        }
    }

    public void run() {
        tries("new", () -> new Absent());
        tries("its method", () -> { Absent.run(); return 0; });
        tries("its Class", () -> Absent.class);
        tries("a cast", () -> { Object o = ""; return o instanceof Absent; });
        tries("an array", () -> new Absent[1].length);
        tries("a method reference", () -> { Runnable r = Absent::run; return 0; });
        tries("one whose superclass is not there", () -> new Heir());
        tries("what it permits", () -> Some.class.getPermittedSubclasses().length);
    }

    public static void main(String[] args) throws Exception {
        var loader = new URLClassLoader(new URL[] {AskedOnce.class.getResource("/")}, null) {
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.contains("Absent") || name.contains("Base")) {
                    System.out.println("  asked for " + name);
                    throw new ClassNotFoundException("no " + name);
                }
                return super.loadClass(name, resolve);
            }
        };
        ((Runnable) loader.loadClass("AskedOnce").getConstructor().newInstance()).run();
    }
}
