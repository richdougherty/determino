package examples.subset;

/** A library that throws an {@code OutOfMemoryError} of its own, as Netty does at its limit of direct memory. */
public final class OwnErrors {
    private OwnErrors() {}

    static final class Library {
        static final class AtTheLimit extends OutOfMemoryError {
            private static final long serialVersionUID = 1;

            AtTheLimit(String message) {
                super(message);
            }
        }

        static void allocate(boolean plain) {
            throw plain ? new OutOfMemoryError("full") : new AtTheLimit("at the limit");
        }

        /** What it catches itself. */
        static String tried(String s) {
            try {
                allocate(true);
                return "allocated";
            } catch (OutOfMemoryError e) {
                try {
                    return "" + s.length();
                } catch (NullPointerException n) {
                    return e.getMessage() + ", " + n.getMessage();
                }
            }
        }
    }

    public static String caught() {
        String out = Library.tried(null);
        for (boolean plain : new boolean[] {true, false}) {
            try {
                Library.allocate(plain);
            } catch (OutOfMemoryError e) {
                out += ", " + e.getMessage();
            }
        }
        return out;
    }
}
