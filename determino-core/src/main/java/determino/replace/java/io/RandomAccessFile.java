package determino.replace.java.io;

import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import nz.rd.determino.internal.sandbox.FilesRt;

/**
 * The guest's {@code java.io.RandomAccessFile} in the sandbox: a file on the host's disk, read and
 * written at a pointer. {@code "rws"} and {@code "rwd"} sync after every write.
 */
public class RandomAccessFile implements DataOutput, DataInput, java.io.Closeable {
    private final boolean writable;
    private final boolean syncEachWrite;
    private final FileDescriptor fd;

    public RandomAccessFile(String name, String mode) throws FileNotFoundException {
        if (name == null) {
            throw new NullPointerException();
        }
        switch (mode) {
            case "r" -> {
                writable = false;
                syncEachWrite = false;
            }
            case "rw" -> {
                writable = true;
                syncEachWrite = false;
            }
            case "rws", "rwd" -> {
                writable = true;
                syncEachWrite = true;
            }
            default -> throw new IllegalArgumentException(
                    "Illegal mode \"" + mode + "\" must be one of \"r\", \"rw\", \"rws\", or \"rwd\"");
        }
        String path = FilesRt.path(name);
        nz.rd.determino.internal.sandbox.OpenFile open;
        try {
            if (!FilesRt.openFile(path, writable, false, false)) {
                throw FilesRt.notFound(path);
            }
            open = FilesRt.opened(path);
            if (FilesRt.files_isDirectory(java.nio.file.Path.of(path))) {
                // A directory opens for a channel's sync, but not here: open(2) refuses it.
                throw new FileNotFoundException(path + " (Is a directory)");
            }
        } catch (FileNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw new FileNotFoundException(
                    path + " (" + (e.getMessage() == null ? e : e.getMessage().replace(path + ": ", "")) + ")");
        }
        this.fd = new FileDescriptor(open);
    }

    public RandomAccessFile(File file, String mode) throws FileNotFoundException {
        this(file.getPath(), mode);
    }

    private void checkOpen() throws IOException {
        if (FilesRt.closed(fd.open)) {
            throw new IOException("Stream Closed");
        }
    }

    public final FileDescriptor getFD() {
        return fd;
    }

    public final determino.replace.java.nio.channels.FileChannel getChannel() {
        if (fd.channel == null) {
            fd.channel =
                    new determino.replace.java.nio.channels.FileChannel(true, writable, false, syncEachWrite, fd.open);
        }
        return fd.channel;
    }

    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    public int read(byte[] b, int off, int len) throws IOException {
        java.util.Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return 0; // Closed too.
        }
        checkOpen();
        return FilesRt.read(fd.open, b, off, len);
    }

    public int read(byte[] b) throws IOException {
        return read(b, 0, b.length);
    }

    @Override
    public final void readFully(byte[] b) throws IOException {
        readFully(b, 0, b.length);
    }

    @Override
    public final void readFully(byte[] b, int off, int len) throws IOException {
        int n = 0;
        while (n < len) {
            int got = read(b, off + n, len - n);
            if (got < 0) {
                throw new EOFException();
            }
            n += got;
        }
    }

    @Override
    public int skipBytes(int n) throws IOException {
        if (n <= 0) {
            return 0;
        }
        checkOpen();
        return (int) FilesRt.skip(fd.open, n);
    }

    public void write(int b) throws IOException {
        write(new byte[] {(byte) b}, 0, 1);
    }

    public void write(byte[] b) throws IOException {
        write(b, 0, b.length);
    }

    public void write(byte[] b, int off, int len) throws IOException {
        java.util.Objects.checkFromIndexSize(off, len, b.length);
        if (len == 0) {
            return; // Closed too.
        }
        checkOpen();
        if (!writable) {
            throw new IOException("Bad file descriptor");
        }
        if (len > 0) {
            FilesRt.writeAt(fd.open, b, off, len);
            if (syncEachWrite) {
                FilesRt.sync(fd.open);
            }
        }
    }

    public long getFilePointer() throws IOException {
        checkOpen();
        return FilesRt.at(fd.open);
    }

    public void seek(long pos) throws IOException {
        if (pos < 0) {
            throw new IOException("Negative seek offset");
        }
        checkOpen();
        FilesRt.seek(fd.open, pos);
    }

    public long length() throws IOException {
        checkOpen();
        return FilesRt.size(fd.open);
    }

    /** Longer: the new bytes read as zeros. Shorter: cut, and the pointer no further than the end. */
    public void setLength(long newLength) throws IOException {
        checkOpen();
        if (!writable) {
            throw new IOException("Bad file descriptor");
        }
        if (newLength < 0) {
            throw new IOException("Invalid argument");
        }
        long len = FilesRt.size(fd.open);
        if (newLength <= len) {
            FilesRt.truncate(fd.open, newLength);
        } else if (newLength > len) {
            FilesRt.writeAt(fd.open, newLength - 1, new byte[1], 0, 1);
        }
    }

    @Override
    public void close() throws IOException {
        fd.close();
    }

    // ---- DataInput ----

    private ByteBuffer readN(int n) throws IOException {
        byte[] b = new byte[n];
        readFully(b);
        return ByteBuffer.wrap(b);
    }

    @Override
    public final boolean readBoolean() throws IOException {
        return readByte() != 0;
    }

    @Override
    public final byte readByte() throws IOException {
        int b = read();
        if (b < 0) {
            throw new EOFException();
        }
        return (byte) b;
    }

    @Override
    public final int readUnsignedByte() throws IOException {
        return readByte() & 0xff;
    }

    @Override
    public final short readShort() throws IOException {
        return readN(2).getShort();
    }

    @Override
    public final int readUnsignedShort() throws IOException {
        return readShort() & 0xffff;
    }

    @Override
    public final char readChar() throws IOException {
        return readN(2).getChar();
    }

    @Override
    public final int readInt() throws IOException {
        return readN(4).getInt();
    }

    @Override
    public final long readLong() throws IOException {
        return readN(8).getLong();
    }

    @Override
    public final float readFloat() throws IOException {
        return readN(4).getFloat();
    }

    @Override
    public final double readDouble() throws IOException {
        return readN(8).getDouble();
    }

    @Override
    public final String readLine() throws IOException {
        StringBuilder s = new StringBuilder();
        int c = -1;
        boolean eol = false;
        while (!eol) {
            switch (c = read()) {
                case -1, '\n' -> eol = true;
                case '\r' -> {
                    eol = true;
                    long cur = getFilePointer();
                    if (read() != '\n') {
                        seek(cur);
                    }
                }
                default -> s.append((char) c);
            }
        }
        return c == -1 && s.length() == 0 ? null : s.toString();
    }

    @Override
    public final String readUTF() throws IOException {
        return DataInputStream.readUTF(this);
    }

    // ---- DataOutput ----

    private void writeN(ByteBuffer b) throws IOException {
        write(b.array(), 0, b.position());
    }

    @Override
    public final void writeBoolean(boolean v) throws IOException {
        write(v ? 1 : 0);
    }

    @Override
    public final void writeByte(int v) throws IOException {
        write(v);
    }

    @Override
    public final void writeShort(int v) throws IOException {
        writeN(ByteBuffer.allocate(2).putShort((short) v));
    }

    @Override
    public final void writeChar(int v) throws IOException {
        writeN(ByteBuffer.allocate(2).putChar((char) v));
    }

    @Override
    public final void writeInt(int v) throws IOException {
        writeN(ByteBuffer.allocate(4).putInt(v));
    }

    @Override
    public final void writeLong(long v) throws IOException {
        writeN(ByteBuffer.allocate(8).putLong(v));
    }

    @Override
    public final void writeFloat(float v) throws IOException {
        writeInt(Float.floatToIntBits(v));
    }

    @Override
    public final void writeDouble(double v) throws IOException {
        writeLong(Double.doubleToLongBits(v));
    }

    @Override
    public final void writeBytes(String s) throws IOException {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) s.charAt(i);
        }
        write(b);
    }

    @Override
    public final void writeChars(String s) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            b.putChar(s.charAt(i));
        }
        writeN(b);
    }

    @Override
    public final void writeUTF(String s) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        new java.io.DataOutputStream(bytes).writeUTF(s);
        write(bytes.toByteArray());
    }
}
