/** null is of every type, also of one whose class file is missing: OfGone$Gone's is, on purpose. */
public class OfGone {
    static class Gone {
    }

    static Object given(int n) {
        return n == 0 ? null : "a text";
    }

    static String tries(java.util.concurrent.Callable<Object> what) throws Exception {
        try {
            return String.valueOf(what.call());
        } catch (LinkageError e) {
            return e.getClass().getSimpleName() + " by " + e.getCause();
        }
    }

    public static void main(String[] args) throws Exception {
        for (int n = 0; n < 2; n++) {
            int which = n;
            System.out.println("cast: " + tries(() -> (Gone) given(which)));
            System.out.println("cast to an array: " + tries(() -> (Gone[]) given(which)));
            System.out.println("instanceof: " + tries(() -> given(which) instanceof Gone));
            System.out.println("instanceof an array: " + tries(() -> given(which) instanceof Gone[]));
        }
    }
}
