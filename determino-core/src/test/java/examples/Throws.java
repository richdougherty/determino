package examples;

/** A main that throws an exception of the program's own class, with a cause. */
public class Throws {
    /** The program's own exception class: one the run loads and rewrites. */
    public static final class Failed extends RuntimeException {
        Failed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static void main(String[] args) {
        System.out.println("before");
        check(args.length);
    }

    private static void check(int n) {
        try {
            Integer.parseInt("not a number");
        } catch (NumberFormatException e) {
            throw new Failed("checked " + n, e);
        }
    }
}
