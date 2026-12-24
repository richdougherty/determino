package examples.generated;

import java.util.function.IntSupplier;

/** Like {@link Racer}, but each increment under the instance's monitor: no update is ever lost. */
public class SyncRacer implements Runnable, IntSupplier {
    private int n;

    @Override
    public void run() {
        synchronized (this) {
            int v = n;
            Thread.yield();
            n = v + 1;
        }
    }

    @Override
    public synchronized int getAsInt() {
        return n;
    }
}
