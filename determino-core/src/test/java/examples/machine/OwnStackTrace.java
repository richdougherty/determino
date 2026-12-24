package examples.machine;

/** Prints its own stacks as a program sees them, as a logger or a test report would. */
public class OwnStackTrace {
    static String frames(StackTraceElement[] st) {
        StringBuilder b = new StringBuilder("[");
        for (StackTraceElement e : st) {
            b.append(' ').append(e);
        }
        return b.append(" ]").toString();
    }

    public static void main(String[] args) {
        System.out.println("--- print");
        new Exception("from the program").printStackTrace(System.out);
        System.out.println("--- get " + frames(new Exception("got").getStackTrace()));
        try {
            Integer.parseInt("x");
        } catch (NumberFormatException e) {
            System.out.println("--- jdk");
            e.printStackTrace(System.out);
        }
        try {
            try {
                throw new IllegalStateException("inner");
            } catch (IllegalStateException inner) {
                throw new IllegalArgumentException("outer", inner);
            }
        } catch (IllegalArgumentException outer) {
            System.out.println("--- cause");
            outer.printStackTrace(System.out);
        }
        System.out.println("--- current " + frames(Thread.currentThread().getStackTrace()));
    }
}
