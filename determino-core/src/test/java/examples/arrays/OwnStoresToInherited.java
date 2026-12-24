package examples.arrays;

import java.util.ArrayList;

/**
 * A program class's inherited methods, the JDK's own code, read and write arrays the thread has just stored to: an
 * exception's {@code setStackTrace}, a list's {@code toArray}. Prints "C.m(f:1) z".
 */
public final class OwnStoresToInherited {
    private OwnStoresToInherited() {}

    static final class Problem extends Exception {}

    static final class Names extends ArrayList<String> {}

    public static void main(String[] args) {
        Problem p = new Problem();
        StackTraceElement[] stack = new StackTraceElement[1];
        stack[0] = new StackTraceElement("C", "m", "f", 1);
        p.setStackTrace(stack);
        Names names = new Names();
        names.add("z");
        String[] into = new String[1];
        into[0] = "old";
        names.toArray(into);
        System.out.print(p.getStackTrace()[0] + " " + into[0]);
    }
}
