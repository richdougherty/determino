package determino.replace.java.io;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import nz.rd.determino.internal.sandbox.FilesRt;

/** The guest's {@code java.io.FileOutputStream} in the sandbox: a file on the host's disk. */
public class FileOutputStream extends OutputStream {
    private final String path;
    private final FileDescriptor fd;
    private final boolean append;
    /** For a standard one, which no file is open for. */
    private boolean closed;

    public FileOutputStream(String name) throws FileNotFoundException {
        this(name, false);
    }

    public FileOutputStream(String name, boolean append) throws FileNotFoundException {
        if (name == null) {
            throw new NullPointerException();
        }
        this.path = FilesRt.path(name);
        this.append = append;
        try {
            FilesRt.openWrite(path, append);
        } catch (FileNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        this.fd = new FileDescriptor(FilesRt.opened(path));
        fd.append = append;
    }

    public FileOutputStream(File file) throws FileNotFoundException {
        this(file.getPath(), false);
    }

    public FileOutputStream(File file, boolean append) throws FileNotFoundException {
        this(file.getPath(), append);
    }

    /** Writes on from where the descriptor stands; {@code FileDescriptor.out} and {@code err} are the run's output. */
    public FileOutputStream(FileDescriptor fd) {
        if (fd == null) {
            throw new NullPointerException();
        }
        this.path = fd.path;
        this.append = fd.append;
        this.fd = fd;
    }

    /** Not the JDK's: writes from the start of a file that is there already, over what it holds ({@code FilesRt}). */
    public static FileOutputStream $determino$over(String path) {
        return new FileOutputStream(new FileDescriptor(FilesRt.opened(path)));
    }

    @Override
    public void write(int b) throws IOException {
        write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        java.util.Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return; // Closed too.
        }
        if (closed()) {
            throw new IOException("Stream Closed");
        }
        if (path == null) {
            nz.rd.determino.internal.sandbox.ProcessRt.out().write(b, off, len);
        } else {
            if (append) {
                FilesRt.write(fd.open, b, off, len);
            } else {
                FilesRt.writeAt(fd.open, b, off, len);
            }
        }
    }

    /** A channel that shares the stream's position (or, appending, writes at the end), as the JDK's does. */
    public determino.replace.java.nio.channels.FileChannel getChannel() {
        if (fd.channel == null) {
            if (fd.path == null) {
                nz.rd.determino.internal.sandbox.Rt.unsupported(
                        "a FileChannel on standard output or error (not modelled)");
            }
            fd.channel = new determino.replace.java.nio.channels.FileChannel(false, true, append, false, fd.open);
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
