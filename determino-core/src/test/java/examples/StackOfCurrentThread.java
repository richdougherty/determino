package examples;

/** A guest that reads its own stack and a new thread's, which hasn't started. */
public final class StackOfCurrentThread {
    public static String scenario() {
        return inner();
    }

    static String inner() {
        StackTraceElement[] st = Thread.currentThread().getStackTrace();
        StackTraceElement[] other = new Thread(() -> {}).getStackTrace();
        return st[0].getMethodName() + " " + st[1].getMethodName() + " " + st[2].getMethodName() + " | " + other.length;
    }
}
