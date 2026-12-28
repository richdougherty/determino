import java.io.Serializable;
import java.util.function.IntSupplier;

/** Threads that each need a class for a lambda of this one. The JDK makes it if it is serializable, else the JVM itself. */
public class Lambdas {
    static final int[] got = new int[3];

    static void one() {
        IntSupplier s = (IntSupplier & Serializable) () -> 1;
        got[0] = s.getAsInt();
    }

    static void two() {
        IntSupplier s = (IntSupplier & Serializable) () -> 2;
        got[1] = s.getAsInt();
    }

    static void three() {
        IntSupplier s = () -> 3;
        got[2] = s.getAsInt();
    }

    public static void main(String[] args) throws Exception {
        Thread[] all = {new Thread(Lambdas::one), new Thread(Lambdas::two), new Thread(Lambdas::three)};
        for (Thread t : all) {
            t.start();
        }
        for (Thread t : all) {
            t.join();
        }
        System.out.println(got[0] + " " + got[1] + " " + got[2]);
    }
}
