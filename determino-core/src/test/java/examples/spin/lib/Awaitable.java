package examples.spin.lib;

/** Something to wait for, with the wait as an interface's default method: a spin the caller never sees. */
public interface Awaitable {
    boolean isReady();

    default void awaitReady() {
        while (!isReady()) {
            // waits, with no hint
        }
    }
}
