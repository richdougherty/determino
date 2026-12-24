package examples.release;

import java.io.InputStream;
import java.net.URL;

/**
 * What a URL reads in a run: a host file through a {@code file:} URL, a file of the run's disk through one, a
 * {@code jar:} of the class path and of anywhere else.
 */
public final class HostFiles {
    private HostFiles() {}

    /** A host file, by a {@code file:} URL: the run's disk has it or it doesn't; the host's is never read. */
    public static final class ViaUrl {
        public static void main(String[] args) throws Exception {
            try (InputStream in = new URL("file:" + args[0]).openStream()) {
                byte[] all = in.readAllBytes();
                System.out.println("read " + all.length + " bytes: "
                        + new String(all, java.nio.charset.StandardCharsets.UTF_8).strip().replace("\n", "|"));
            } catch (Exception e) {
                System.out.println("caught " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
    }

    /** The same file by its path. */
    public static final class ViaPath {
        public static void main(String[] args) throws Exception {
            try (InputStream in = java.nio.file.Files.newInputStream(java.nio.file.Path.of(args[0]))) {
                byte[] all = in.readAllBytes();
                System.out.println("read " + all.length + " bytes: "
                        + new String(all, java.nio.charset.StandardCharsets.UTF_8).strip().replace("\n", "|"));
            } catch (Exception e) {
                System.out.println("caught " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
    }

    /** A file of the run's disk through a {@code file:} URL: read, a directory listed, with the JDK's headers. */
    public static final class RunFile {
        private RunFile() {}

        public static final class ThroughUrl {
            public static void main(String[] args) throws Exception {
                java.net.URLConnection c = new URL("file:" + args[0]).openConnection();
                System.out.println("type=" + c.getContentType() + " length=" + c.getContentLengthLong()
                        + " header=" + c.getHeaderField("content-length") + " fields=" + c.getHeaderFields().keySet().stream().sorted().toList());
                try (InputStream in = c.getInputStream()) {
                    System.out.println("read: " + new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
                try (InputStream in = new URL("file:" + args[1]).openStream()) {
                    System.out.println("dir: "
                            + new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip().replace("\n", ","));
                }
            }
        }
    }

    /** {@code jar:} URLs: of the class path, read; of anywhere else on the host's disk, refused. */
    public static final class JarUrl {
        private JarUrl() {}

        public static final class ThroughUrl {
            public static void main(String[] args) throws Exception {
                for (String spec : args) {
                    try (InputStream in = new URL(spec).openStream()) {
                        System.out.println("read " + in.readAllBytes().length + " bytes");
                    } catch (Exception e) {
                        System.out.println("caught " + e.getClass().getSimpleName() + ": " + e.getMessage());
                    }
                }
            }
        }
    }
}
