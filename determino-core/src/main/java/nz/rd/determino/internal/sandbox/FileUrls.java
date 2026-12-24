package nz.rd.determino.internal.sandbox;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * A {@code file:} URL of the run's disk, opened as the JDK opens one on its own ({@code FileURLConnection}): the
 * JDK's file URL handler reads the host's disk, so a program's file URL that names none of the class path
 * ({@link ClassPath}) comes here instead and reads the run's file. A directory lists its names, sorted, each on a
 * line; the headers are the JDK's.
 */
final class FileUrls {
    private FileUrls() {}

    /** The connection of {@code u}, whose file on the run's disk is {@code file}. */
    static URLConnection connect(URL u, Path file) {
        return new Connection(u, file.toFile());
    }

    private static final class Connection extends URLConnection {
        private final File file;
        private final String filename;
        private InputStream in;
        private boolean directory;
        private List<String> files;
        private long length = -1, lastModified;
        private boolean headers;
        /** The response headers, in the order the JDK's file connection gives them. */
        private final Map<String, List<String>> fields = new LinkedHashMap<>();

        Connection(URL u, File file) {
            super(u);
            this.file = file;
            this.filename = file.getPath();
        }

        @Override
        public void connect() throws IOException {
            if (connected) {
                return;
            }
            directory = FilesRt.file_isDirectory(file);
            if (directory) {
                String[] list = FilesRt.file_list(file);
                if (list == null) {
                    throw new FileNotFoundException(filename + " exists, but is not accessible");
                }
                files = new ArrayList<>(List.of(list));
            } else {
                in = new BufferedInputStream(new determino.replace.java.io.FileInputStream(filename));
            }
            connected = true;
        }

        private void headers() {
            if (headers) {
                return;
            }
            try {
                connect();
            } catch (IOException e) {
                // A missing file: no headers, as the JDK's.
                return;
            }
            length = FilesRt.file_length(file);
            lastModified = FilesRt.file_lastModified(file);
            if (!directory) {
                String type = JvmGlobals.urlConnection_guessContentTypeFromName(filename);
                put("content-type", type == null ? "content/unknown" : type);
                put("content-length", String.valueOf(length));
            } else {
                put("content-type", "text/plain");
            }
            if (lastModified != 0) {
                SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
                format.setTimeZone(TimeZone.getTimeZone("GMT"));
                put("last-modified", format.format(new Date(lastModified)));
            }
            headers = true;
        }

        private void put(String name, String value) {
            fields.computeIfAbsent(name, k -> new ArrayList<>(1)).add(value);
        }

        @Override
        public Map<String, List<String>> getHeaderFields() {
            headers();
            Map<String, List<String>> copy = new LinkedHashMap<>();
            fields.forEach((k, v) -> copy.put(k, List.copyOf(v)));
            return copy;
        }

        @Override
        public String getHeaderField(String name) {
            headers();
            if (name == null) {
                return null;
            }
            for (Map.Entry<String, List<String>> e : fields.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) {
                    return e.getValue().get(e.getValue().size() - 1);
                }
            }
            return null;
        }

        @Override
        public String getHeaderField(int n) {
            return nth(n)[1];
        }

        @Override
        public String getHeaderFieldKey(int n) {
            return nth(n)[0];
        }

        /** The {@code n}th header's name and value: over the headers, then nulls. */
        private String[] nth(int n) {
            headers();
            int i = 0;
            for (Map.Entry<String, List<String>> e : fields.entrySet()) {
                for (String v : e.getValue()) {
                    if (i == n) {
                        return new String[] {e.getKey(), v};
                    }
                    i++;
                }
            }
            return new String[] {null, null};
        }

        @Override
        public int getContentLength() {
            headers();
            return length > Integer.MAX_VALUE ? -1 : (int) length;
        }

        @Override
        public long getContentLengthLong() {
            headers();
            return length;
        }

        @Override
        public long getLastModified() {
            headers();
            return lastModified;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            connect();
            if (in != null) {
                return in;
            }
            if (files == null) {
                throw new FileNotFoundException(filename);
            }
            files.sort(Collator.getInstance());
            StringBuilder listing = new StringBuilder();
            for (String name : files) {
                listing.append(name).append('\n');
            }
            in = new ByteArrayInputStream(listing.toString().getBytes(StandardCharsets.UTF_8));
            return in;
        }

        @Override
        @SuppressWarnings("removal")
        public java.security.Permission getPermission() {
            return new java.io.FilePermission(filename, "read");
        }
    }
}
