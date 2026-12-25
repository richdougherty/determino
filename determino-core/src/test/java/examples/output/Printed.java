package examples.output;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

/** What a program prints without ending the line, and stack traces printed to a {@code System.err} it has set. */
public final class Printed {
    private Printed() {}

    public static void beforeAnException() {
        System.out.print("half a line");
        throw new IllegalStateException("thrown");
    }

    public static void beforeADeadlock() throws InterruptedException {
        Thread other = new Thread(() -> waitForEver("other waits"));
        other.start();
        waitForEver("main waits");
    }

    private static void waitForEver(String says) {
        Object lock = new Object();
        synchronized (lock) {
            System.out.print(says);
            try {
                lock.wait();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    public static void beforeALoop() {
        System.out.print("looping");
        while (true) {
            Thread.yield();
        }
    }

    private static class Own extends RuntimeException {
        @Override
        public void printStackTrace() {
            System.out.println("its own");
        }
    }

    private static class OwnTo extends RuntimeException {
        @Override
        public void printStackTrace(PrintStream to) {
            to.print("its own to a stream");
        }
    }

    /** The first line of what each writes to the program's own {@code System.err}. */
    public static String traces() {
        String plain = captured(new IllegalStateException("plain"));
        String own = captured(new Own());
        String ownTo = captured(new OwnTo());
        return plain + "; " + own + "; " + ownTo;
    }

    private static String captured(Throwable t) {
        PrintStream was = System.err;
        ByteArrayOutputStream to = new ByteArrayOutputStream();
        System.setErr(new PrintStream(to, true));
        try {
            t.printStackTrace();
        } finally {
            System.setErr(was);
        }
        return to.toString().lines().findFirst().orElse("nothing");
    }
}
