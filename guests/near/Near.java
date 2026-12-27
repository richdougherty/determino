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
}
