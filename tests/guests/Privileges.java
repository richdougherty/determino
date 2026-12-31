import java.io.InputStream;
import java.security.AccessControlContext;
import java.security.AccessControlException;
import java.security.AccessController;
import java.security.AllPermission;
import java.security.CodeSource;
import java.security.Permission;
import java.security.Permissions;
import java.security.PrivilegedAction;
import java.security.ProtectionDomain;
import java.util.PropertyPermission;

/** Whose code is on the stack, as AccessController finds it: each line says whether a permission is there. */
@SuppressWarnings({"removal", "deprecation"})
public class Privileges {
    public static final Permission HOME = new PropertyPermission("user.home", "read");
    public static final Permission NAME = new PropertyPermission("user.name", "read");

    /** What a class with all permissions does for others. */
    public static class Trusted implements PrivilegedAction<String> {
        public String run() {
            return may(HOME) + " " + may(NAME);
        }

        /** Here, as a method of the program's own class would be on the stack too. */
        static String may(Permission p) {
            try {
                AccessController.checkPermission(p);
                return "yes";
            } catch (AccessControlException e) {
                return "no";
            }
        }
    }

    public static class Service implements java.util.function.Function<String, String> {
        public String apply(String how) {
            PrivilegedAction<String> asks = new Trusted();
            return switch (how) {
                case "plain" -> asks.run();
                case "privileged" -> AccessController.doPrivileged(asks);
                case "context" -> AccessController.doPrivileged(asks, (AccessControlContext) null);
                case "nothing" -> AccessController.doPrivileged(asks, NOTHING);
                case "limited" -> AccessController.doPrivileged(asks, null, HOME);
                case "twice" -> AccessController.doPrivileged(
                        (PrivilegedAction<String>) () -> AccessController.doPrivileged(asks, null, HOME, NAME), null, NAME);
                case "combiner" -> AccessController.doPrivilegedWithCombiner(asks);
                case "by reflection" -> reflected(asks);
                case "limited combiner" -> AccessController.doPrivilegedWithCombiner(asks, null, HOME);
                default -> throw new IllegalArgumentException(how);
            };
        }

        @SuppressWarnings("unchecked")
        static String reflected(PrivilegedAction<String> asks) {
            try {
                return (String) AccessController.class.getMethod("doPrivileged", PrivilegedAction.class).invoke(null, asks);
            } catch (ReflectiveOperationException e) {
                return e.toString();
            }
        }
    }

    /** Has no permission, and calls who has all. */
    public static class Visitor implements java.util.function.Function<String, String> {
        static java.util.function.Function<String, String> service;

        public String apply(String how) {
            return service.apply(how);
        }
    }

    public static final AccessControlContext NOTHING =
            new AccessControlContext(new ProtectionDomain[] {new ProtectionDomain(null, new Permissions())});

    public static String ask(Permission p) {
        try {
            AccessController.checkPermission(p);
            return "yes";
        } catch (AccessControlException e) {
            return "no";
        }
    }

    record Caller(java.util.function.Function<String, String> of, String how, String[] told, int at) implements Runnable {
        public void run() {
            told[at] = of.apply(how);
        }
    }

    static final AccessControlContext OWN = new AccessControlContext(new ProtectionDomain[] {Privileges.class.getProtectionDomain()});

    /** Defines a class of this program again, with these permissions. */
    static class Loader extends ClassLoader {
        final boolean all;

        Loader(boolean all) {
            super(Privileges.class.getClassLoader());
            this.all = all;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("Privileges$") || findLoadedClass(name) != null) {
                return findLoadedClass(name) != null ? findLoadedClass(name) : super.loadClass(name, resolve);
            }
            Permissions may = new Permissions();
            if (all) {
                may.add(new AllPermission());
            }
            try (InputStream in = Privileges.class.getResourceAsStream("/" + name + ".class")) {
                byte[] b = in.readAllBytes();
                CodeSource from = new CodeSource(null, (java.security.cert.Certificate[]) null);
                return defineClass(name, b, 0, b.length, new ProtectionDomain(from, may));
            } catch (java.io.IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    @SuppressWarnings("unchecked")
    static java.util.function.Function<String, String> make(boolean all, String name) throws Exception {
        Class<?> c = new Loader(all).loadClass(name);
        return (java.util.function.Function<String, String>) c.getDeclaredConstructor().newInstance();
    }

    public static void main(String[] args) throws Exception {
        String[] all = {"plain", "privileged", "context", "nothing", "limited", "twice", "combiner", "limited combiner",
            "by reflection"};
        java.util.function.Function<String, String> service = make(true, "Privileges$Service");
        java.util.function.Function<String, String> visitor = make(false, "Privileges$Visitor");
        java.lang.reflect.Field f = visitor.getClass().getDeclaredField("service");
        f.setAccessible(true);
        f.set(null, service);
        System.out.println("this class: " + ask(HOME) + ", its version: " + ask(new PropertyPermission("java.version", "read")));
        System.out.println("by the JDK: " + java.util.stream.Stream.of(HOME).map(Privileges::ask).toList());
        for (String how : all) {
            // From a thread that was given all, with only the JDK's code and these below it.
            String[] told = new String[2];
            Thread t = AccessController.doPrivileged((PrivilegedAction<Thread>) () -> new Thread(new Caller(service, how, told, 0)), OWN);
            t.start();
            t.join();
            Thread u = AccessController.doPrivileged((PrivilegedAction<Thread>) () -> new Thread(new Caller(visitor, how, told, 1)), OWN);
            u.start();
            u.join();
            System.out.println(how + ": " + service.apply(how) + ", " + visitor.apply(how) + ", on a thread " + told[0] + ", " + told[1]);
        }
        // The same through a context, and what a thread is given.
        AccessControlContext here = AccessController.getContext();
        System.out.println("a context: " + may(here, HOME) + " " + may(here, new PropertyPermission("java.version", "read")));
        AccessControlContext[] seen = new AccessControlContext[1];
        AccessController.doPrivileged((PrivilegedAction<Void>) () -> {
            seen[0] = AccessController.getContext();
            return null;
        }, NOTHING);
        System.out.println("a context within: " + may(seen[0], new PropertyPermission("java.version", "read")));
        Thread t = AccessController.doPrivileged((PrivilegedAction<Thread>) () -> new Thread(() -> {
            System.out.println("a thread: " + ask(new PropertyPermission("java.version", "read")));
        }), NOTHING);
        t.start();
        t.join();
        t = new Thread(() -> System.out.println("another: " + ask(new PropertyPermission("java.version", "read"))));
        t.start();
        t.join();
        System.out.println("equal: " + here.equals(AccessController.getContext()));
    }

    static String may(AccessControlContext c, Permission p) {
        try {
            c.checkPermission(p);
            return "yes";
        } catch (AccessControlException e) {
            return "no";
        }
    }
}
