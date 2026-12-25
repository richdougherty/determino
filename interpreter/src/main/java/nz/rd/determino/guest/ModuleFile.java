package nz.rd.determino.guest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.Optional;

/** A file of one of the JDK's modules: as a ModuleReader hands it over, and as the connection of its jrt: URL. */
final class ModuleFile extends URLConnection {
    private final byte[] bytes;

    private ModuleFile(URL url, byte[] bytes) {
        super(url);
        this.bytes = bytes;
    }

    /** The stream of a file with these bytes; null is no such file. */
    static Optional<InputStream> opened(byte[] bytes) {
        return Optional.ofNullable(bytes).map(ByteArrayInputStream::new);
    }

    static URLConnection connection(URL url, byte[] bytes) {
        return new ModuleFile(url, bytes);
    }

    @Override
    public void connect() throws IOException {
        if (bytes == null) {
            throw new IOException(url.getPath().substring(1) + " not found");
        }
    }

    @Override
    public InputStream getInputStream() throws IOException {
        connect();
        return new ByteArrayInputStream(bytes);
    }

    @Override
    public long getContentLengthLong() {
        return bytes == null ? -1 : bytes.length;
    }

    @Override
    public int getContentLength() {
        return (int) getContentLengthLong();
    }
}
