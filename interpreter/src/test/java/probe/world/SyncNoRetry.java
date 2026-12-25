package probe.world;

/** {@link SyncRetry} giving up at the first failed sync, as D7 says a program must. */
public class SyncNoRetry {
    public static Object run() throws Exception {
        SyncRetry.retry = false;
        return SyncRetry.run();
    }

    public static Object recover() throws Exception {
        return SyncRetry.recover();
    }
}
