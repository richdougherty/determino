/** Two threads of one name, which wait for ever. */
public class OneName {
    static volatile int started;

    public static void main(String[] args) {
        started = 1;
        for (int i = 0; i < 2; i++) new Thread(java.util.concurrent.locks.LockSupport::park, "worker").start();
    }
}
