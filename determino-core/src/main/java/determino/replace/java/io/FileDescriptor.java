package determino.replace.java.io;

import java.io.IOException;
import java.io.SyncFailedException;
import nz.rd.determino.internal.sandbox.FilesRt;
import nz.rd.determino.internal.sandbox.OpenFile;

/**
 * The guest's {@code java.io.FileDescriptor} in the sandbox: an open file on the host's disk, with the offset that
 * every stream made from it shares; {@code sync} is fsync. The three standard ones have no file: reading
 * {@link #in} finds it empty, and what is written to {@link #out} or {@link #err} is the run's output.
 */
public final class FileDescriptor {
    public static final FileDescriptor in = new FileDescriptor();
    public static final FileDescriptor out = new FileDescriptor();
    public static final FileDescriptor err = new FileDescriptor();

    final String path;
    /** Where the next read or write through this descriptor happens (not used when appending), and whether it is open. */
    final OpenFile open;
    /** Opened for appending: every write lands at the end. */
    boolean append;

    /** The channel over it, once a stream has been asked for one: closed with it. */
    determino.replace.java.nio.channels.FileChannel channel;

    public FileDescriptor() {
        this(new OpenFile());
    }

    FileDescriptor(OpenFile open) {
        this.path = open.path();
        this.open = open;
    }

    public boolean valid() {
        return path == null || FilesRt.isOpen(open);
    }

    /** The standard ones stay open, as the JDK's do. */
    void close() {
        if (path == null) {
            return;
        }
        if (channel != null) {
            channel.shut(); // Its locks go too.
        } else {
            FilesRt.close(open);
        }
    }

    /** What the file holds reaches the disk: a power cut after this loses none of it. */
    public void sync() throws SyncFailedException {
        if (path == null || FilesRt.closed(open)) {
            throw new SyncFailedException("sync failed");
        }
        try {
            FilesRt.sync(open);
        } catch (IOException e) {
            throw new SyncFailedException("sync failed");
        }
    }
}
