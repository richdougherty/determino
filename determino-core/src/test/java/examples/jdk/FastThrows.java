package examples.jdk;

/** For FastThrowTest: exceptions that the JVM throws many times, and what the program sees of them. */
public final class FastThrows {
    private FastThrows() {}

    /**
     * Each of the exceptions HotSpot may throw without a message, but an array's two: an access to one is determino's hook,
     * where 2,000 runs brought none.
     */
    public enum Kind {
        NULL,
        DIVISION,
        CAST;

        int fail(Object number, Integer none, int zero) {
            return switch (this) {
                case NULL -> compare(1, none);
                case DIVISION -> 1 / zero;
                case CAST -> ((String) number).length();
            };
        }
    }

    private static String shown(RuntimeException e) {
        return e.getClass().getSimpleName() + " " + (e.getMessage() != null) + " " + (e.getStackTrace().length > 0);
    }

    /** Caught as what it is: the last of so many, or the first that says nothing. */
    public static String caught(String named, int times) {
        Kind kind = Kind.valueOf(named);
        String last = "";
        for (int i = 0; i < times; i++) {
            try {
                kind.fail(1, null, 0);
            } catch (ArithmeticException | ClassCastException e) {
                last = shown(e);
            } catch (NullPointerException e) {
                last = shown(e);
            }
            if (last.contains("false")) {
                break;
            }
        }
        return last;
    }

    /** Caught by the JDK's code, or by none: with the last thrown, the thread ends. */
    public static String ends(int times) {
        for (int i = 0; i < times; i++) {
            java.util.concurrent.FutureTask<Integer> task = new java.util.concurrent.FutureTask<>(() -> FastThrows.compare(1, null));
            task.run();
        }
        return "" + compare(1, null);
    }

    private static int compare(Integer a, Integer b) {
        return a.compareTo(b);
    }

    /** One of the program's own making that looks the same: nothing to tell. */
    public static String own(int ignored) {
        try {
            NullPointerException e = new NullPointerException();
            e.setStackTrace(new StackTraceElement[0]);
            throw e;
        } catch (NullPointerException e) {
            return shown(e);
        }
    }
}
