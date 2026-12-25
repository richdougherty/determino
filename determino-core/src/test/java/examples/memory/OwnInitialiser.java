package examples.memory;

/** One thread, which reads a field, uses an interface whose initialiser writes the field, and reads it again: "0 1", always. */
public final class OwnInitialiser {
    private OwnInitialiser() {}

    private static final class Counter {
        int n;

        int get() {
            return n;
        }
    }

    private static final Counter counter = new Counter();

    private interface Late {
        Object SET = set();

        static Object set() {
            counter.n = 1;
            return "set";
        }
    }

    public static String readsWhatItWrote() {
        int before = counter.get();
        Object used = Late.SET;
        return before + " " + counter.get();
    }
}
