package determino.replace.java.nio.channels;

import determino.replace.java.nio.channels.spi.AbstractSelectableChannel;
import determino.replace.java.nio.channels.spi.SelectorProvider;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import nz.rd.determino.internal.sandbox.SocketsRt;

/** The guest's {@code java.nio.channels.Pipe} in the sandbox: a pipe of the run's own. */
public abstract class Pipe {
    protected Pipe() {}

    public static Pipe open() throws IOException {
        return SelectorProvider.provider().openPipe();
    }

    public abstract SourceChannel source();

    public abstract SinkChannel sink();

    /** Not the JDK's: for the provider, which is in another package. */
    public static Pipe $determino$open() {
        int id = SocketsRt.pipeOpen();
        SourceChannel source = new SourceChannel(id);
        SinkChannel sink = new SinkChannel(id);
        return new Pipe() {
            @Override
            public SourceChannel source() {
                return source;
            }

            @Override
            public SinkChannel sink() {
                return sink;
            }
        };
    }

    /** The end that is read. */
    public static class SourceChannel extends AbstractSelectableChannel
            implements java.nio.channels.ReadableByteChannel, java.nio.channels.ScatteringByteChannel {
        private final int id;

        SourceChannel(int id) {
            this.id = id;
        }

        @Override
        public final int validOps() {
            return SelectionKey.OP_READ;
        }

        @Override
        protected int readyOps() {
            return !open || SocketsRt.pipeReadable(id) ? SelectionKey.OP_READ : 0;
        }

        @Override
        protected void $determino$option(boolean sets) {
            SocketsRt.pipeOption(this, id, sets);
        }

        @Override
        protected void implClose() {
            SocketsRt.pipeClose(this, id, true);
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            return (int) read(new ByteBuffer[] {dst}, 0, 1);
        }

        @Override
        public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, length, dsts.length);
            if ($determino$closed()) {
                throw new ClosedChannelException();
            }
            Buffers.checkWritable(dsts, offset, length);
            byte[] b = new byte[Buffers.remaining(dsts, offset, length)];
            if (b.length == 0) {
                return 0;
            }
            int n = blocking
                    ? SocketsRt.interruptibly(this, () -> SocketsRt.pipeRead(id, b, true))
                    : SocketsRt.pipeRead(id, b, false);
            Buffers.scatter(b, n, dsts, offset, length);
            return n;
        }

        @Override
        public long read(ByteBuffer[] dsts) throws IOException {
            return read(dsts, 0, dsts.length);
        }
    }

    /** The end that is written to. */
    public static class SinkChannel extends AbstractSelectableChannel
            implements java.nio.channels.WritableByteChannel, java.nio.channels.GatheringByteChannel {
        private final int id;

        SinkChannel(int id) {
            this.id = id;
        }

        @Override
        public final int validOps() {
            return SelectionKey.OP_WRITE;
        }

        @Override
        protected int readyOps() {
            return !open || SocketsRt.pipeWritable(id) ? SelectionKey.OP_WRITE : 0;
        }

        @Override
        protected void $determino$option(boolean sets) {
            SocketsRt.pipeOption(this, id, sets);
        }

        @Override
        protected void implClose() {
            SocketsRt.pipeClose(this, id, false);
        }

        @Override
        public int write(ByteBuffer src) throws IOException {
            return (int) write(new ByteBuffer[] {src}, 0, 1);
        }

        @Override
        public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, length, srcs.length);
            if ($determino$closed()) {
                throw new ClosedChannelException();
            }
            int[] starts = Buffers.positions(srcs, offset, length);
            byte[] b = Buffers.gather(srcs, offset, length);
            if (b.length == 0) {
                return 0;
            }
            int n = 0;
            try {
                n = blocking
                        ? SocketsRt.interruptibly(this, () -> SocketsRt.pipeWrite(id, b, true))
                        : SocketsRt.pipeWrite(id, b, false);
            } finally {
                Buffers.giveBack(b.length - n, srcs, offset, length, starts);
            }
            return n;
        }

        @Override
        public long write(ByteBuffer[] srcs) throws IOException {
            return write(srcs, 0, srcs.length);
        }
    }
}
