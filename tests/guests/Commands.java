import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Counts the commands of one connection. A command ends with CR, LF or both. */
public class Commands {
    public static void main(String[] args) throws IOException {
        try (ServerSocket listener = new ServerSocket(7000); Socket socket = listener.accept()) {
            byte[] buffer = new byte[256];
            StringBuilder command = new StringBuilder();
            for (int n; (n = socket.getInputStream().read(buffer)) > 0; ) {
                for (int i = 0; i < n; i++) {
                    char c = (char) buffer[i];
                    if (c != '\r' && c != '\n') {
                        command.append(c);
                        continue;
                    }
                    // CR and LF are one end, but the LF may still be on its way.
                    if (c == '\r' && i + 1 < n && buffer[i + 1] == '\n') i++;
                    socket.getOutputStream().write(("<" + command + ">").getBytes(StandardCharsets.US_ASCII));
                    command.setLength(0);
                }
            }
        }
    }
}
