package examples.machine;

/**
 * The program's own reflective call shows in its stack traces, as on a JVM; and a throwable of its own that overrides
 * setStackTrace and getCause is printed without either being called.
 */
public class ReflectiveStack {
    static class Picky extends Exception {
        Picky(String message, Throwable cause) {
            super(message, cause);
        }

        @Override
        public void setStackTrace(StackTraceElement[] stack) {
            System.out.println("setStackTrace was called");
            super.setStackTrace(stack);
        }
    }

    /** Its cause is its own getCause's, which a JVM's printing calls. */
    static class OwnCause extends Exception {
        final Exception other;

        OwnCause(Exception other) {
            super("own cause");
            this.other = other;
        }

        @Override
        public Throwable getCause() {
            return other;
        }
    }

    public static void target() {
        new Exception("reflected").printStackTrace(System.out);
    }

    public static void main(String[] args) throws Exception {
        ReflectiveStack.class.getMethod("target").invoke(null);
        System.out.println("--- picky");
        new Picky("picky", new Picky("cause", null)).printStackTrace(System.out);
        System.out.println("--- got " + new Picky("got", null).getStackTrace().length);
        Exception other = new Exception("other");
        System.out.println("--- own cause");
        new OwnCause(other).printStackTrace(System.out);
    }
}
