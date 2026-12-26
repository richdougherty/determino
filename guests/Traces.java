/** Where exceptions say they are from: caught, with a cause, and one that nobody takes. */
public class Traces {
    static void deep(int n) {
        if (n == 0) {
            System.arraycopy(new int[1], 0, new int[1], 0, 2);
        }
        deep(n - 1);
    }

    static class Checked extends Exception {
        Checked(Throwable cause) {
            super("wrapped", cause);
        }
    }

    public static void main(String[] args) throws Exception {
        try {
            deep(2);
        } catch (RuntimeException e) {
            new Checked(e).printStackTrace(System.out);
        }
        int[] none = {};
        System.out.println(none[0]);
    }
}
