package examples.jdk;

import java.util.function.UnaryOperator;

/** Strings interned: one object for equal ones, a literal's, and nothing of the runs before. */
public class Interned {
    private static String made(String end) {
        return new StringBuilder("interned-").append(end).toString();
    }

    /** Whether a string made as the run goes is the first of its kind in the JVM. */
    public static String own() {
        String s = made("own");
        UnaryOperator<String> intern = String::intern;
        String t = made("own again");
        return (s.intern() == s) + " " + (intern.apply(t) == t);
    }

    /** What holds on every JVM. */
    public static String equalOnes() {
        String s = made("equal").intern();
        return (made("equal").intern() == s) + " " + (s.intern() == s) + " " + (made("literal").intern() == "interned-literal") + " "
                + ("interned-literal".intern() == "interned-literal");
    }

    /** Two threads intern equal strings: which was first, by whose object it is. */
    public static String two() throws InterruptedException {
        String[] own = {made("two"), made("two")};
        boolean[] first = new boolean[2];
        Thread t = new Thread(() -> first[1] = own[1].intern() == own[1]);
        t.start();
        first[0] = own[0].intern() == own[0];
        t.join();
        return first[0] + " " + first[1];
    }
}
