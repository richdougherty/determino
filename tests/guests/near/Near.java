package near;

public class Near {
    String name() {
        return "Near";
    }

    public static String of(Near n) {
        return n.name();
    }

    /** Overrides it, and opens it to the other package. */
    public static class Open extends Near {
        @Override
        public String name() {
            return "Open";
        }
    }

    /** From here the first one can be overridden again, whatever stands between. */
    public static class Back extends far.Far {
        String name() {
            return "Back";
        }
    }

    /** A variable of another package can hold one, and no code there may name it. */
    static class Hidden {
        @Override
        public String toString() {
            return "Hidden";
        }
    }

    public static Hidden hidden() {
        return new Hidden();
    }
}
