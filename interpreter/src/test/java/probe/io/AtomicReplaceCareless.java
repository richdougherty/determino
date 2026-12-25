package probe.io;

/** {@link AtomicReplace} without its syncs. */
public class AtomicReplaceCareless {
    public static Object run() throws Exception {
        AtomicReplace.careful = false;
        return AtomicReplace.run();
    }
}
