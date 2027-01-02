/** What an error of the runtime's own making knows of where it was thrown. */
public class Full {
    static long[] keep;

    static void fill() {
        keep = new long[1 << 28];
    }

    public static void main(String[] args) {
        try {
            fill();
            System.out.println("no error");
        } catch (OutOfMemoryError e) {
            // How much the heap may grow to next depends on what the runtime itself has made before.
            System.out.println(e.getMessage().replaceAll("target footprint \\d+", "target footprint N"));
            StackTraceElement[] trace = e.getStackTrace();
            System.out.println(trace.length + " " + trace[0].getMethodName() + " " + trace[trace.length - 1].getMethodName());
            System.out.println(e.getCause() + " " + e.getSuppressed().length);
        }
        try {
            Class.forName("no.such.Class", true, null);
        } catch (Throwable e) {
            System.out.println(e + " / " + e.getCause());
        }
    }
}
