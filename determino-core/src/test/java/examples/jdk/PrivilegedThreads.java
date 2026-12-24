package examples.jdk;

import java.security.AccessControlContext;
import java.security.AccessController;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** What a security manager would ask of a thread. */
public final class PrivilegedThreads {
    private PrivilegedThreads() {}

    /** Whether a pool's thread has the access control context of the code that made the pool's factory. */
    @SuppressWarnings("removal")
    public static String sameContext() throws Exception {
        AccessControlContext mine = AccessController.getContext();
        ExecutorService pool = Executors.newSingleThreadExecutor(Executors.privilegedThreadFactory());
        try {
            return "same " + pool.submit(() -> mine.equals(AccessController.getContext())).get();
        } finally {
            pool.shutdown();
        }
    }
}
