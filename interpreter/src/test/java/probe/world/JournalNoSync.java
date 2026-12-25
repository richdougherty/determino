package probe.world;

/** {@link Journal} without the sync after each record. */
public class JournalNoSync {
    public static Object run() throws Exception {
        Journal.syncRecords = false;
        return Journal.run();
    }

    public static Object recover() throws Exception {
        return Journal.recover();
    }
}
