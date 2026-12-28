/** One exception that is caught, and one by the JVM that isn't. */
public class Throws {
    static int length(String s) {
        return s.length();
    }

    static void caught() {
        try {
            throw new IllegalStateException("caught");
        } catch (IllegalStateException e) {
            System.out.println(e.getMessage());
        }
    }

    public static void main(String[] args) {
        caught();
        length(null);
    }
}
