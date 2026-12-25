package determino.replace.java.nio.channels;

import java.nio.ByteBuffer;
import nz.rd.determino.internal.sandbox.JdkCallsRt;

/** What the sandbox's channels do with the several buffers of one gathering write or scattering read: one operation. */
final class Buffers {
    private Buffers() {}

    /** For a read, which fills no read-only buffer, one with no room left either. */
    static void checkWritable(ByteBuffer[] dsts, int offset, int length) {
        for (int i = offset; i < offset + length; i++) {
            if (dsts[i].isReadOnly()) {
                throw new IllegalArgumentException("Read-only buffer");
            }
        }
    }

    static int remaining(ByteBuffer[] buffers, int offset, int length) {
        long n = 0;
        for (int i = offset; i < offset + length; i++) {
            n += buffers[i].remaining();
        }
        return (int) Math.min(n, Integer.MAX_VALUE - 8);
    }

    /** What the buffers hold, in turn, taken from them. */
    static byte[] gather(ByteBuffer[] srcs, int offset, int length) {
        byte[] b = new byte[remaining(srcs, offset, length)];
        int at = 0;
        for (int i = offset; i < offset + length && at < b.length; i++) {
            int n = Math.min(srcs[i].remaining(), b.length - at);
            JdkCallsRt.copyUsesBuffer(srcs[i], n, false);
            srcs[i].get(b, at, n);
            at += n;
        }
        return b;
    }

    /** The last {@code n} bytes {@link #gather} took, given back: a short write leaves them in their buffers. */
    static void giveBack(int n, ByteBuffer[] srcs, int offset, int length, int[] starts) {
        for (int i = offset + length - 1; i >= offset && n > 0; i--) {
            int back = Math.min(n, srcs[i].position() - starts[i - offset]);
            srcs[i].position(srcs[i].position() - back);
            n -= back;
        }
    }

    static int[] positions(ByteBuffer[] buffers, int offset, int length) {
        int[] at = new int[length];
        for (int i = 0; i < length; i++) {
            at[i] = buffers[offset + i].position();
        }
        return at;
    }

    /** The first {@code n} bytes of {@code b}, into the buffers in turn. */
    static void scatter(byte[] b, int n, ByteBuffer[] dsts, int offset, int length) {
        int at = 0;
        for (int i = offset; i < offset + length && at < n; i++) {
            int k = Math.min(dsts[i].remaining(), n - at);
            JdkCallsRt.copyUsesBuffer(dsts[i], k, true);
            dsts[i].put(b, at, k);
            at += k;
        }
    }
}
