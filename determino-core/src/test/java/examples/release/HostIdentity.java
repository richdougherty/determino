package examples.release;

/**
 * Objects the host made, printed by identity: what a run says of them should be the same in every run, as the run's
 * own objects are.
 */
public final class HostIdentity {
    private HostIdentity() {}

    /** Things whose {@code toString} is the identity hash: the run's own, and the host's. */
    public static final class Printed {
        public static void main(String[] args) {
            Object plain = new Object();
            System.out.println("plain " + plain + " " + plain.hashCode() + " " + System.identityHashCode(plain));
            ClassLoader loader = Printed.class.getClassLoader();
            System.out.println("loader " + loader.hashCode() + " " + System.identityHashCode(loader) + " " + loader);
            Module module = Printed.class.getModule();
            System.out.println("module " + module + " " + module.hashCode());
            ThreadGroup group = Thread.currentThread().getThreadGroup();
            System.out.println("group " + group + " " + group.hashCode() + " " + System.identityHashCode(group));
            Thread self = Thread.currentThread();
            System.out.println("thread " + self.hashCode() + " " + System.identityHashCode(self) + " " + self);
            System.out.println("class " + Printed.class.hashCode() + " " + System.identityHashCode(Printed.class));
            Package pkg = Printed.class.getPackage();
            System.out.println("package " + (pkg == null ? "null" : pkg.hashCode() + " " + pkg.getName()));
            System.out.println("protection " + Printed.class.getProtectionDomain().hashCode());
            ClassLoader parent = loader.getParent();
            System.out.println("parent " + parent);
        }
    }

    /** A class with a hashCode of its own and the default toString: the JDK prints its hashCode, not the identity. */
    public static final class OwnHash {
        @Override
        public int hashCode() {
            return 42;
        }

        public static void main(String[] args) {
            System.out.println("own " + new OwnHash());
        }
    }

    /** A lambda and an array, printed by identity. */
    public static final class Lambda implements Runnable {
        public static void main(String[] args) {
            Runnable r = new Lambda()::run;
            Runnable[] rs = {r, r};
            System.out.println("lambda " + r + " " + r.hashCode() + " " + System.identityHashCode(r));
            System.out.println("array " + rs + " " + rs[0].hashCode());
            System.out.println("anonymous " + new Object() {
                int x = 1;
            });
        }

        @Override
        public void run() {}
    }
}
