package probe.world;

/** {@link Journal} with each record synced, but never the directory that holds the journal's name. */
public class JournalNoNameSync {
    public static Object run() throws Exception {
        Journal.syncName = false;
        return Journal.run();
    }

    public static Object recover() throws Exception {
        return Journal.recover();
    }
}
