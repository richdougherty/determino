package probe.net;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/**
 * One end writes five bytes and closes while a byte of the other's is unread, by Socket.close, by SocketChannel.close,
 * and by a close with linger 0. What does the other read after the five bytes, twice, and what is its next write told?
 * (mac-windows.md section 2, rows "CloseChannel" and "closed with linger 0"; linux-sockets.md "Closing".)
 */
public class CloseUnread {
    public static Object run() throws Exception {
        String out = "";
        try (ServerSocket server = new ServerSocket(7010); Socket c = new Socket("127.0.0.1", 7010)) {
            Socket s = server.accept();
            c.getOutputStream().write('?');
            s.getOutputStream().write("hello".getBytes());
            s.close();
            out += "Socket.close: " + rest(c);
        }
        try (ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress("127.0.0.1", 7011)); Socket c = new Socket("127.0.0.1", 7011)) {
            SocketChannel s = server.accept();
            c.getOutputStream().write('?');
            s.write(ByteBuffer.wrap("hello".getBytes()));
            s.close();
            out += "; SocketChannel.close: " + rest(c);
        }
        try (ServerSocket server = new ServerSocket(7012); Socket c = new Socket("127.0.0.1", 7012)) {
            Socket s = server.accept();
            s.getOutputStream().write("hello".getBytes());
            s.setSoLinger(true, 0);
            s.close();
            out += "; linger 0: " + rest(c);
        }
        return out;
    }

    /** Reads until the end or a refusal, then once more; then writes. */
    private static String rest(Socket c) throws IOException {
        InputStream in = c.getInputStream();
        String out = "";
        int bytes = 0;
        for (int reads = 0; reads < 2; ) {
            try {
                int b = in.read();
                if (b >= 0) {
                    bytes++;
                    continue;
                }
                out += (reads == 0 ? bytes + " bytes, " : ", ") + "the end";
            } catch (IOException e) {
                out += (reads == 0 ? bytes + " bytes, " : ", ") + e.getClass().getSimpleName() + " " + e.getMessage();
            }
            reads++;
        }
        try {
            c.getOutputStream().write('!');
            out += ", write ok";
        } catch (IOException e) {
            out += ", write: " + e.getClass().getSimpleName() + " " + e.getMessage();
        }
        return out;
    }
}
