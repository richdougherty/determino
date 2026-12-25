package probe.net;

/** {@link FullBuffer} with a peer that never reads. */
public class FullBufferNoReader {
    public static Object run() throws Exception {
        FullBuffer.reads = false;
        return FullBuffer.run();
    }
}
