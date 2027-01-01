import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Handles and methods that are looked up for a class before it is known whether they can be used. */
public class LooksAhead {
    abstract static class Abstract {
        Abstract() { }
    }
    interface Interface { }
    interface Named { Object name(); }
    record Both(String name, int size) implements Named { }

    static void looks(Class<?> of) {
        MethodHandle made;
        try {
            made = MethodHandles.lookup().findConstructor(of, MethodType.methodType(void.class));
        } catch (Throwable e) {
            System.out.println(of.getSimpleName() + " looked up: " + e);
            return;
        }
        try {
            System.out.println(made.type() + " " + made.invoke());
        } catch (Throwable e) {
            System.out.println(made.type() + " invoked: " + e);
        }
    }

    public static void main(String[] args) {
        looks(Abstract.class);
        looks(Interface.class);
        looks(int[].class);
        looks(Number.class);
        for (var part : Both.class.getRecordComponents()) { System.out.println(part.getAccessor()); }
    }
}
