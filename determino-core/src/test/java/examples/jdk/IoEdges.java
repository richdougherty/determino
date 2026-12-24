package examples.jdk;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PipedReader;
import java.io.PipedWriter;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.Pipe;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.channels.spi.SelectorProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/** As {@link Edges}, for pipes, files, sockets and channels. */
public final class IoEdges {
    private IoEdges() {}

    private static final InetAddress HERE = InetAddress.getLoopbackAddress();

    private static final class Said {
        private final StringBuffer lines = new StringBuffer();

        /** What a call gives or throws, less what differs from run to run: ports and temporary directories. */
        void of(String what, Callable<?> call) {
            String result;
            try {
                result = String.valueOf(call.call());
            } catch (Exception e) {
                result = e.getClass().getSimpleName() + " " + e.getMessage();
            }
            lines.append(what).append(": ").append(result.replaceAll("/\\S*/", "").replaceAll("edges\\d+", "edges")).append('\n');
        }

        void interrupted(String what, Callable<?> call) {
            Thread.currentThread().interrupt();
            of(what, () -> {
                try {
                    return call.call();
                } finally {
                    lines.append("interrupted ").append(Thread.interrupted()).append(", ");
                }
            });
        }

        @Override
        public String toString() {
            return lines.toString();
        }
    }

    /** Runs {@code body} on another thread, and gives what it throws. */
    private static final class Other {
        private final AtomicReference<Exception> thrown = new AtomicReference<>();
        private final Thread thread;

        Other(Callable<?> body) {
            thread = new Thread(() -> {
                try {
                    body.call();
                } catch (Exception e) {
                    thrown.set(e);
                }
            });
            thread.start();
        }

        String ends() throws InterruptedException {
            thread.join();
            Exception e = thrown.get();
            return e == null ? "ended" : e.getClass().getSimpleName() + " " + e.getMessage();
        }
    }

    /** {@code java.io}'s pipes, whose ends wait for each other. */
    public static String pipes() throws Exception {
        Said said = new Said();
        said.of("not connected", () -> new PipedInputStream().read());
        said.of("more than it holds", () -> {
            PipedInputStream in = new PipedInputStream(4);
            PipedOutputStream out = new PipedOutputStream(in);
            Other writer = new Other(() -> {
                out.write(new byte[10]);
                out.close();
                return null;
            });
            return in.readAllBytes().length + " " + writer.ends();
        });
        PipedInputStream left = new PipedInputStream();
        PipedOutputStream leaves = new PipedOutputStream(left);
        new Other(() -> {
            leaves.write(1);
            return null;
        }).ends();
        said.of("from a writer that ended", left::read);
        said.of("the next", left::read);
        said.of("connected twice", () -> new PipedOutputStream(left));
        said.interrupted("read", () -> {
            PipedInputStream in = new PipedInputStream();
            new PipedOutputStream(in);
            return in.read();
        });
        said.of("characters", () -> {
            PipedReader reader = new PipedReader();
            PipedWriter writer = new PipedWriter(reader);
            writer.write("ab");
            writer.close();
            return reader.read() + " " + reader.read() + " " + reader.read();
        });
        return said.toString();
    }

    /** Files that aren't there, or aren't files. */
    public static String files() throws Exception {
        Said said = new Said();
        Path dir = Files.createTempDirectory("edges");
        Path file = dir.resolve("file");
        Path none = dir.resolve("none");
        Files.writeString(file, "h\u00e9llo\nx");
        said.of("read", () -> Files.size(file) + " " + Files.readAllLines(file).size());
        said.of("read, none", () -> Files.readString(none));
        said.of("read, a directory", () -> Files.readString(dir));
        said.of("the bytes of a directory", () -> Files.readAllBytes(dir).length);
        said.of("the lines of a directory", () -> Files.readAllLines(dir));
        said.of("stream, none", () -> new FileInputStream(none.toFile()));
        said.of("create, there", () -> Files.createFile(file));
        said.of("delete, not empty", () -> {
            Files.delete(dir);
            return "deleted";
        });
        said.of("past the end", () -> {
            try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "rw")) {
                f.seek(20);
                f.write(1);
                long grown = f.length();
                f.setLength(3);
                return grown + " " + f.length() + " " + f.getFilePointer() + " " + f.read();
            }
        });
        try (FileChannel reads = FileChannel.open(file, StandardOpenOption.READ);
                FileChannel writes = FileChannel.open(file, StandardOpenOption.WRITE)) {
            said.of("write, open to read", () -> reads.write(ByteBuffer.allocate(1)));
            said.of("lock", () -> writes.lock().isValid());
            said.of("lock it again", writes::tryLock);
            said.interrupted("read a channel", () -> reads.read(ByteBuffer.allocate(1)));
            said.of("open then", reads::isOpen);
        }
        said.of("move onto one", () -> Files.move(Files.copy(file, none), file));
        return said.toString();
    }

    /** The real path of what is there, and of what isn't. */
    public static String realPaths() throws Exception {
        Said said = new Said();
        Path dir = Files.createTempDirectory("edges").toRealPath();
        Path file = Files.writeString(dir.resolve("file"), "x");
        said.of("a file", () -> file.toRealPath().equals(file));
        said.of("a directory", () -> dir.toRealPath().equals(dir));
        said.of("a longer way", () -> dir.resolve("../" + dir.getFileName() + "/./file").toRealPath().equals(file));
        said.of("no links", () -> file.toRealPath(LinkOption.NOFOLLOW_LINKS).equals(file));
        said.of("none", () -> dir.resolve("none").toRealPath());
        PathMaker real = Path::toRealPath;
        said.of("by a method reference", () -> real.of(file).equals(file));
        return said.toString();
    }

    private interface PathMaker {
        Path of(Path path) throws IOException;
    }

    /** A channel of the program's own, over an array, as H2 and Jimfs have for their files in memory. */
    private static final class Memory extends FileChannel {
        private final byte[] bytes = "in memory".getBytes(StandardCharsets.ISO_8859_1);
        private final StringBuffer closes;
        private int position;

        Memory(StringBuffer closes) {
            this.closes = closes;
        }

        @Override
        public int read(ByteBuffer to) throws IOException {
            boolean done = false;
            try {
                begin();
                if (!isOpen()) {
                    throw new ClosedChannelException();
                }
                int n = Math.min(to.remaining(), bytes.length - position);
                to.put(bytes, position, n);
                position += n;
                done = true;
                return n;
            } finally {
                end(done);
            }
        }

        @Override
        public long read(ByteBuffer[] to, int offset, int length) throws IOException {
            return read(to[offset]);
        }

        @Override
        public int write(ByteBuffer from) {
            throw new NonWritableChannelException();
        }

        @Override
        public long write(ByteBuffer[] from, int offset, int length) {
            throw new NonWritableChannelException();
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public FileChannel position(long to) {
            position = (int) to;
            return this;
        }

        @Override
        public long size() {
            return bytes.length;
        }

        @Override
        public FileChannel truncate(long size) {
            return this;
        }

        @Override
        public void force(boolean metaData) {}

        @Override
        public long transferTo(long from, long count, WritableByteChannel to) {
            return 0;
        }

        @Override
        public long transferFrom(ReadableByteChannel from, long to, long count) {
            return 0;
        }

        @Override
        public int read(ByteBuffer to, long at) {
            return -1;
        }

        @Override
        public int write(ByteBuffer from, long at) {
            throw new NonWritableChannelException();
        }

        @Override
        public MappedByteBuffer map(MapMode mode, long at, long size) {
            throw new UnsupportedOperationException(mode.toString());
        }

        @Override
        public FileLock lock(long at, long size, boolean shared) {
            return new FileLock(this, at, size, shared) {
                private boolean released;

                @Override
                public boolean isValid() {
                    return !released && Memory.this.isOpen();
                }

                @Override
                public void release() {
                    released = true;
                }
            };
        }

        @Override
        public FileLock tryLock(long at, long size, boolean shared) {
            return size == 0 ? null : lock(at, size, shared);
        }

        @Override
        protected void implCloseChannel() {
            closes.append("closed while open ").append(isOpen()).append(' ');
        }
    }

    public static String ownFileChannel() throws Exception {
        Said said = new Said();
        StringBuffer closes = new StringBuffer();
        FileChannel channel = new Memory(closes);
        ByteBuffer to = ByteBuffer.allocate(4);
        said.of("read", () -> channel.read(to) + " " + new String(to.array(), StandardCharsets.ISO_8859_1));
        said.of("read into several", () -> channel.position(2).read(new ByteBuffer[] {ByteBuffer.allocate(3)}));
        said.of("as another type", () -> ((SeekableByteChannel) channel).position() + " " + channel.size());
        said.of("write", () -> channel.write(to));
        said.of("map", () -> channel.map(FileChannel.MapMode.READ_ONLY, 0, 1));
        FileLock shared = channel.lock(1, 5, true);
        said.of(
                "a shared lock",
                () -> shared.position() + " " + shared.size() + " " + shared.isShared() + " " + shared.isValid() + " "
                        + shared.overlaps(5, 1) + shared.overlaps(6, 1) + " " + (shared.channel() == channel)
                        + (shared.acquiredBy() == channel) + " " + shared.toString().replaceAll("^.*\\[", ""));
        shared.close();
        said.of("closed", shared::isValid);
        said.of("the whole", () -> channel.lock().size() == Long.MAX_VALUE && !channel.tryLock().isShared());
        said.of("before the start", () -> channel.lock(-1, 1, true));
        said.of("less than nothing", () -> channel.lock(0, -1, true));
        said.of("open", channel::isOpen);
        said.interrupted("read, interrupted", () -> channel.read(ByteBuffer.allocate(1)));
        said.of("open then", channel::isOpen);
        channel.close();
        return said + closes.toString();
    }

    /** {@code java.nio}'s pipes, blocking and not, with a selector, and closed at either end. */
    public static String nioPipes() throws Exception {
        Said said = new Said();
        Pipe pipe = Pipe.open();
        Pipe.SourceChannel source = pipe.source();
        Pipe.SinkChannel sink = pipe.sink();
        said.of("operations", () -> source.validOps() + " " + sink.validOps() + " " + source.isBlocking());
        said.of("write", () -> sink.write(ByteBuffer.wrap("hello".getBytes(StandardCharsets.ISO_8859_1))));
        ByteBuffer two = ByteBuffer.allocate(2);
        ByteBuffer ten = ByteBuffer.allocate(10);
        said.of("read into several", () -> source.read(new ByteBuffer[] {two, ten}) + " " + two + " " + ten);
        said.of("nothing", () -> sink.write(ByteBuffer.allocate(0)) + " " + source.read(ByteBuffer.allocate(0)));
        Other writer = new Other(() -> sink.write(ByteBuffer.allocate(100_000)));
        said.of("more than it holds", () -> {
            ByteBuffer all = ByteBuffer.allocate(100_000);
            while (all.hasRemaining()) {
                source.read(all);
            }
            return writer.ends();
        });
        source.configureBlocking(false);
        sink.configureBlocking(false);
        said.of("none there", () -> source.read(ten));
        try (Selector selector = Selector.open()) {
            SelectionKey reads = source.register(selector, SelectionKey.OP_READ);
            SelectionKey writes = sink.register(selector, SelectionKey.OP_WRITE);
            said.of("empty", () -> selector.selectNow() + " " + reads.isReadable() + " " + writes.isWritable());
            selector.selectedKeys().clear();
            said.of("until it takes no more", () -> { // In whole pages, as Linux's pipe is of 16 of them.
                int written = 0;
                for (int n; (n = sink.write(ByteBuffer.allocate(40_960))) > 0; ) {
                    written += n;
                }
                return written;
            });
            said.of("full", () -> selector.selectNow() + " " + reads.isReadable() + " " + writes.isWritable());
            selector.selectedKeys().clear();
            said.of("a little room", () -> {
                int read = source.read(ByteBuffer.allocate(4095));
                return read + " " + sink.write(ByteBuffer.allocate(4096));
            });
            said.of("register to write", () -> source.register(selector, SelectionKey.OP_WRITE));
            said.of("block, registered", () -> source.configureBlocking(true));
            sink.close();
            said.of("the rest", () -> source.read(ByteBuffer.allocate(100_000)));
            said.of("closed at the other end", () -> selector.select() + " " + reads.isReadable() + " " + writes.isValid());
            said.of("the end", () -> source.read(ten));
            said.of("write, closed", () -> sink.write(ByteBuffer.allocate(1)));
        }
        source.close();
        source.close();
        said.of("read, closed", () -> source.read(ten));
        Pipe broken = Pipe.open();
        broken.source().close();
        said.of("write, no reader", () -> broken.sink().write(ByteBuffer.allocate(1)));
        Pipe slow = Pipe.open();
        Other reader = new Other(() -> slow.source().read(ByteBuffer.allocate(1)));
        Thread.sleep(50);
        slow.source().close();
        said.of("closed under a reader", reader::ends);
        Pipe idle = Pipe.open();
        said.interrupted("read, interrupted", () -> idle.source().read(ByteBuffer.allocate(1)));
        said.of("open then", () -> idle.source().isOpen() + " " + idle.sink().isOpen());
        Pipe given = SelectorProvider.provider().openPipe();
        said.of("the provider's", () -> given.sink().write(new ByteBuffer[] {ByteBuffer.allocate(2), ByteBuffer.allocate(3)}));
        return said.toString();
    }

    /** {@code InetAddress}'s methods through the classes that inherit them. */
    public static String addresses() {
        Said said = new Said();
        said.of("by name", () -> Inet4Address.getByName("127.0.0.1").isLoopbackAddress());
        said.of("all by name", () -> Inet6Address.getAllByName("127.0.0.1").length);
        said.of("the loopback", () -> Inet6Address.getLoopbackAddress().isLoopbackAddress());
        said.of("its name", () -> ((Inet4Address) Inet4Address.getByName("localhost")).getHostName());
        said.of("none", () -> Inet4Address.getByName("none.invalid") == null);
        NameLookup lookup = Inet4Address::getByName;
        said.of("by a method reference", () -> lookup.of("127.0.0.1").isLoopbackAddress());
        return said.toString();
    }

    private interface NameLookup {
        InetAddress of(String name) throws IOException;
    }

    /** Sockets that time out, are shut or are closed under a reader. */
    public static String sockets() throws Exception {
        Said said = new Said();
        try (ServerSocket server = new ServerSocket(0, 5, HERE);
                Socket socket = new Socket(HERE, server.getLocalPort());
                Socket peer = server.accept()) {
            socket.setSoTimeout(5);
            said.of("read, 5 ms", () -> socket.getInputStream().read());
            socket.setSoTimeout(0);
            said.of("connect again", () -> {
                socket.connect(server.getLocalSocketAddress());
                return "connected";
            });
            socket.shutdownOutput();
            said.of("write, shut", () -> {
                socket.getOutputStream().write(1);
                return "written";
            });
            said.of("shut again", () -> {
                socket.shutdownOutput();
                return "shut";
            });
            said.of("its peer reads", () -> peer.getInputStream().read());
            said.of("and again", () -> peer.getInputStream().read());
            Other reader = new Other(() -> socket.getInputStream().read());
            Thread.sleep(20);
            socket.close();
            said.of("read, closed meanwhile", reader::ends);
            said.of("closed", () -> socket.isClosed() + " " + socket.isConnected());
            said.of("its stream", socket::getInputStream);
            server.setSoTimeout(5);
            said.of("accept, 5 ms", server::accept);
        }
        said.of("not connected", () -> new Socket().getInputStream());
        said.of("no such port", () -> new InetSocketAddress(70_000));
        return said.toString();
    }

    /** Channels and selectors: modes, keys, and channels shut or closed. */
    public static String channels() throws Exception {
        Said said = new Said();
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(HERE, 0));
                Selector selector = Selector.open();
                SocketChannel channel = SocketChannel.open(server.getLocalAddress());
                SocketChannel peer = server.accept()) {
            server.configureBlocking(false);
            said.of("accept, none", server::accept);
            said.of("register, blocking", () -> channel.register(selector, SelectionKey.OP_READ));
            peer.configureBlocking(false);
            SelectionKey key = peer.register(selector, SelectionKey.OP_READ, "attached");
            said.of("block, registered", () -> peer.configureBlocking(true));
            said.of("read, nothing", () -> peer.read(ByteBuffer.allocate(3)));
            said.of("selectNow", selector::selectNow);
            channel.write(ByteBuffer.wrap(new byte[] {1, 2, 3}));
            said.of("select", () -> selector.select() + " " + key.isReadable() + " " + key.isWritable());
            said.of("select, not taken out", selector::selectNow);
            ByteBuffer read = ByteBuffer.allocate(8);
            said.of("read", () -> peer.read(read) + " " + read);
            channel.shutdownOutput();
            said.of("write, shut", () -> channel.write(ByteBuffer.allocate(1)));
            said.of("open then", channel::isOpen);
            selector.selectedKeys().clear();
            said.of("at the end", () -> selector.select() + " " + peer.read(read));
            selector.wakeup();
            selector.wakeup();
            key.cancel();
            said.of("cancelled", () -> key.isValid() + " " + selector.keys().size());
            said.of("woken", selector::select);
            said.of("its keys", () -> selector.keys().size());
            said.of("a cancelled key", key::interestOps);
            said.of("select(-1)", () -> selector.select(-1));
            said.interrupted("select", selector::select);
            channel.close();
            said.of("read, closed", () -> channel.read(read));
        }
        for (boolean interrupted : new boolean[] {false, true}) {
            ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(HERE, 0));
            Other accepts = new Other(server::accept);
            Thread.sleep(20);
            if (interrupted) {
                accepts.thread.interrupt();
            } else {
                server.close();
            }
            said.of(interrupted ? "accept, interrupted" : "accept, closed meanwhile", accepts::ends);
            said.of("open then", server::isOpen);
        }
        said.of("read, not connected", () -> {
            try (SocketChannel fresh = SocketChannel.open()) {
                return fresh.read(ByteBuffer.allocate(1));
            }
        });
        said.of("a closed selector", () -> {
            Selector closed = Selector.open();
            closed.close();
            return closed.select();
        });
        return said.toString();
    }
}
