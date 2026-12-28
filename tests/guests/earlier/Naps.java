import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/** `Thread.sleep`, which is native in 17 and takes milliseconds, and the JDK's own image of its classes, read as a file system. */
public class Naps {
    static void tries(long millis, int nanos) throws Exception {
        long from = System.nanoTime();
        try {
            if (nanos == 0) Thread.sleep(millis); else Thread.sleep(millis, nanos);
            long took = (System.nanoTime() - from) / 1_000_000;
            System.out.println(millis + " " + nanos + ": " + (took >= millis ? "long enough" : "only " + took));
        } catch (IllegalArgumentException | InterruptedException e) {
            System.out.println(millis + " " + nanos + ": " + e + ", interrupted " + Thread.interrupted() + ", in " + e.getStackTrace()[0]);
        }
    }

    public static void main(String[] args) throws Exception {
        tries(50, 0);
        tries(20, 600_000);
        tries(0, 0);
        tries(-1, 0);
        tries(1, -1);
        Thread.currentThread().interrupt();
        tries(5, 0);
        for (long millis : new long[] {Long.MAX_VALUE, 1L << 45}) {
            Thread main = Thread.currentThread();
            new Thread(() -> {
                while (main.getState() != Thread.State.TIMED_WAITING) Thread.onSpinWait();
                main.interrupt();
            }).start();
            tries(millis, 0);
        }
        byte[] object = Files.readAllBytes(Path.of(URI.create("jrt:/java.base/java/lang/Object.class")));
        System.out.println(Integer.toHexString(object[0] & 0xff) + " of " + (object[7] & 0xff));
    }
}
