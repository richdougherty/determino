import java.io.*;
import java.net.*;

/** Prints the frames of one connection: a byte that says how long it is, and so many bytes. Unless it is careful, it takes one read to be enough. */
public class Frames {
    public static void main(String[] args) throws IOException {
        boolean careful = args.length > 0;
        try (ServerSocket listener = new ServerSocket(7000); Socket socket = listener.accept()) {
            InputStream in = socket.getInputStream();
            for (int length; (length = in.read()) >= 0; ) {
                byte[] frame = new byte[length];
                if (careful) {
                    in.readNBytes(frame, 0, length);
                } else {
                    in.read(frame);
                }
                System.out.println(new String(frame, "US-ASCII").replace('\0', '.'));
            }
        }
    }
}
