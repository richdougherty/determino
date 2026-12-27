package far;

public class Far extends near.Near {
    /** Another method than Near's: that one can't be seen from here. */
    String name() {
        return "Far";
    }

    public static String ofFar(Far f) {
        return f.name();
    }

    public static class Opened extends near.Near.Open {
        @Override
        public String name() {
            return "Opened";
        }
    }
}
