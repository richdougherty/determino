package nz.rd.determino.world;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A message to a server, and what came back: an entry of {@link Exchanges}.
 *
 * @param path the names of the messages sent on this connection, this one last
 * @param reply the bytes that came back
 * @param ended how the server ended the connection; empty if it is still open
 * @param unreached why the server did not come to rest; empty if it did
 */
public record Exchange(List<String> path, byte[] reply, Optional<Client.End> ended, Optional<String> unreached) {
    /** The reply as a text, a character for each byte. */
    public String text() {
        return new String(reply, StandardCharsets.ISO_8859_1);
    }

    static String shown(byte[] bytes) {
        StringBuilder all = new StringBuilder();
        for (byte b : bytes) {
            char c = (char) (b & 0xff);
            all.append(switch (c) {
                case '\n' -> "\\n";
                case '\r' -> "\\r";
                case '\t' -> "\\t";
                case '\\' -> "\\\\";
                default -> c >= ' ' && c < 127 ? String.valueOf(c) : String.format("\\x%02x", (int) c);
            });
        }
        return all.toString();
    }

    /** The message and its reply, indented under the one before it. */
    @Override
    public String toString() {
        String came = "\"" + shown(reply) + "\"" + ended.map(e -> " " + e.name().toLowerCase(Locale.ROOT)).orElse("");
        return "  ".repeat(path.size() - 1) + path.get(path.size() - 1) + ": " + unreached.map(u -> "not reached: " + u).orElse(came);
    }
}
