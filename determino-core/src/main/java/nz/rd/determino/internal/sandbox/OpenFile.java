package nz.rd.determino.internal.sandbox;

import java.io.IOException;

/**
 * A file a program has open, as the operating system keeps it for a descriptor: where the next read or write is, and
 * whether it is still open. A stream, its descriptor and its channel share one. A read or a write at the position
 * takes it and moves it in one step, as the operating system does (and {@code FileChannel}, under a lock): two
 * threads writing through one stream never write over each other.
 *
 * <p>Read and written only by {@link Disks}, each time in a step that touches the file by the run's name for it
 * ({@link Names}): a search compares it with the steps of other runs, where it is another object.
 */
public final class OpenFile {
    /** Where it was opened: the file may have been renamed since, or deleted, and stays {@link #file}. */
    final String path;
    /** Null for a directory, and for the standard streams. */
    final Disks.FileState file;

    long at;
    /** Never true again once false. */
    boolean open = true;

    /** One of the standard streams, which no file is open for. */
    public OpenFile() {
        this(null, null);
    }

    OpenFile(String path, Disks.FileState file) {
        this.path = path;
        this.file = file;
    }

    public String path() {
        return path;
    }

    void check() throws IOException {
        if (!open) {
            throw new IOException("Stream Closed");
        }
    }
}
