package determino.replace.java.io;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import nz.rd.determino.internal.sandbox.FilesRt;

/** The guest's {@code java.io.FileInputStream} in the sandbox: a file on the host's disk, read where it stands. */
public class FileInputStream extends InputStream {
    private final String path;
    private final FileDescriptor fd;
    /** For a standard one, which no file is open for. */
    private boolean closed;

    public FileInputStream(String name) throws FileNotFoundException {
        if (name == null) {
            throw new NullPointerException();
        }
        this.path = FilesRt.path(name);
        try {
            FilesRt.openRead(path);
        } catch (FileNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        this.fd = new FileDescriptor(FilesRt.opened(path));
    }

    public FileInputStream(File file) throws FileNotFoundException {
        this(file.getPath());
    }

    /** Reads on from where the descriptor stands; {@code FileDescriptor.in} is empty. */
    public FileInputStream(FileDescriptor fd) {
        if (fd == null) {
            throw new NullPointerException();
        }
        this.path = fd.path;
        this.fd = fd;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        java.util.Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return 0; // Closed too.
        }
        if (closed()) {
            throw new IOException("Stream Closed");
        }
        if (path == null) {
            return -1; // FileDescriptor.in
        }
        return FilesRt.read(fd.open, b, off, len);
    }

    @Override
    public long skip(long n) throws IOException {
        if (closed()) {
            throw new IOException("Stream Closed");
        }
        if (path == null) {
            return 0;
        }
        return FilesRt.skip(fd.open, n);
    }

    @Override
    public int available() throws IOException {
        if (closed()) {
            throw new IOException("Stream Closed");
        }
        if (path == null) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, FilesRt.available(fd.open));
    }

    /** A channel that shares the stream's position, as the JDK's does. */
    public determino.replace.java.nio.channels.FileChannel getChannel() {
        if (fd.channel == null) {
            if (fd.path == null) {
                nz.rd.determino.internal.sandbox.Rt.unsupported("a FileChannel on standard input (not modelled)");
            }
            fd.channel = new determino.replace.java.nio.channels.FileChannel(true, false, false, false, fd.open);
        }
        return fd.channel;
    }

    private boolean closed() {
        return path == null ? closed : FilesRt.closed(fd.open);
    }

    public final FileDescriptor getFD() {
        return fd;
    }

    @Override
    public void close() {
        closed = true;
        fd.close();
    }
}
