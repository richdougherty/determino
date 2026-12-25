package probe.world;

/** {@link FullDisk} ignoring what its write is told. */
public class FullDiskCareless {
    public static Object run() throws Exception {
        FullDisk.careful = false;
        return FullDisk.run();
    }
}
