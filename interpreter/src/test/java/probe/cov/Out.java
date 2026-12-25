package probe.cov;

/** System.out and System.err print into the run's own output; the outcome is what else it computed. */
public class Out {
    public static Object run() {
        System.out.println("hello " + 42);
        System.out.printf("%s-%d%n", "x", 7);
        System.err.print("err");
        System.out.print('c');
        System.out.println(1.5);
        return "printed " + System.identityHashCode(Out.class.getName()) / Integer.MAX_VALUE + System.lineSeparator().length() + (new Object().hashCode() == new Object().hashCode());
    }
}
