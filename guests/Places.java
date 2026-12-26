import far.Far;
import java.util.function.Supplier;
import near.Near;

/** Which method a call comes to if two packages have one of that name, and which lambdas are one object. */
public class Places {
    static Runnable nothing() {
        return () -> {};
    }

    static Supplier<Object> something(Object o) {
        return () -> o;
    }

    public static void main(String[] args) {
        Near[] all = {new Near(), new Far(), new Near.Open(), new Far.Opened(), new Near.Back()};
        for (Near n : all) {
            System.out.println(n.getClass().getName() + ": " + Near.of(n));
        }
        System.out.println(Far.ofFar(new Far()) + ", " + Far.ofFar(new Near.Back()));
        System.out.println(nothing() == nothing());
        System.out.println(something(all) == something(all));
    }
}
