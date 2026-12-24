package examples;

/** A guest that stalls on a real monitor of a class of the host's, for StallsTest. */
public final class HostMonitorStall {
    /**
     * {@link Stalling#realMonitor} with a class of the host's, now that java.util is always the run's copy: "holder"
     * sleeps inside {@code StringBuffer.append(Object)}, which calls the value's {@code toString} holding the buffer's
     * real monitor; main's {@code String.valueOf} calls the buffer's {@code toString} itself, and blocks on it for real.
     */
    public static String realMonitor() throws Exception {
        StringBuffer buffer = new StringBuffer();
        Object slow = new Object() {
            @Override
            public String toString() {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                return "slow";
            }
        };
        Thread holder = new Thread(() -> buffer.append(slow), "holder");
        holder.start();
        Thread.sleep(10);
        return String.valueOf(buffer);
    }
}
