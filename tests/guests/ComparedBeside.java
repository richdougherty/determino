import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/** Equal arrays are compared while there is another thread, which does nothing. */
class ComparedBeside {
    public static void main(String[] args) {
        Thread other = new Thread(LockSupport::park);
        other.setDaemon(true);
        other.start();
        compare();
    }

    static void compare() {
        byte[] a = "java.util.ArrayDeque".getBytes(), b = a.clone();
        int wrong = 0;
        for (int from = 0; from < 10; from++) {
            if (Arrays.mismatch(a, from, a.length, b, from, b.length) != -1) {
                wrong++;
            }
        }
        System.out.println(wrong + " wrong");
    }
}
