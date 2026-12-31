import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Method handles for `super.m()` where the class above has no code for m. */
public class AbstractSpecial {
    abstract static class Above {
        abstract int none();

        int some() {
            return 1;
        }
    }

    interface Beside {
        int other();
    }

    static class Library extends java.util.AbstractList<String> {
        public String get(int i) {
            return "";
        }

        public int size() {
            return 0;
        }

        static void look() {
            try {
                MethodType t = MethodType.methodType(Object.class, int.class);
                MethodHandle h = MethodHandles.lookup().findSpecial(java.util.AbstractList.class, "get", t, Library.class);
                System.out.println(h.invoke(new Library(), 1));
            } catch (Throwable e) {
                System.out.println(e + ", " + e.getCause());
            }
        }
    }

    static class Below extends Above implements Beside {
        int none() {
            return 2;
        }

        int some() {
            return 3;
        }

        public int other() {
            return 4;
        }

        static void look(Class<?> in, String name) {
            try {
                MethodHandle h = MethodHandles.lookup().findSpecial(in, name, MethodType.methodType(int.class), Below.class);
                System.out.println(name + ": " + h.type());
                System.out.println((int) h.invoke(new Below()));
            } catch (Throwable e) {
                System.out.println(name + ": " + e + ", " + e.getCause());
            }
        }
    }

    public static void main(String[] args) {
        Below.look(Above.class, "some");
        Below.look(Above.class, "none");
        Below.look(Beside.class, "other");
        Below.look(Below.class, "none");
        Library.look();
    }
}
