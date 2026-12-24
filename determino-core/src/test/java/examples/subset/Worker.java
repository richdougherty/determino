package examples.subset;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Program code with the hook kinds a class treated other than UNDER_TEST keeps ({@code ProgramSubsetTest}). */
public final class Worker {
    private int value;
    private boolean ready;
    private int started;
    private boolean released;

    /** Starts a thread that sets {@link #started}, and waits on this object's monitor for {@link #produce}. */
    public int startAndAwait() throws InterruptedException {
        Thread helper = new Thread(() -> {
            synchronized (this) {
                started++;
            }
        }, "helper");
        helper.start();
        synchronized (this) {
            while (!ready) {
                wait();
            }
        }
        helper.join();
        synchronized (this) {
            return value + started;
        }
    }

    public synchronized void produce(int v) {
        value = v;
        ready = true;
        notifyAll();
    }

    public String roundTrip(String name, String text) throws java.io.IOException {
        Path p = Path.of(name);
        Files.writeString(p, text, StandardCharsets.UTF_8);
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    public void release() {
        released = true;
    }

    /** A bare spin: no call in the loop, so where the class takes no steps, nothing else can run. */
    public void spinUntilReleased() {
        while (!released) {
            // Spin.
        }
    }

    /** A spin that says so ({@code Thread.onSpinWait}): a step of the run's wherever it is. */
    public void spinWaitUntilReleased() {
        while (!released) {
            Thread.onSpinWait();
        }
    }
}
