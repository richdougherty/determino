import java.io.InputStream;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;

/**
 * "unread": the server's selector watches nothing while the client writes more than fits, and waits.
 * "both": each end waits for the other to speak first. "closed": the server closes with bytes that it hasn't read.
 */
public class Stuck {
    public static void main(String[] args) throws Exception {
        ServerSocketChannel listener = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 7000));
        Thread client = new Thread(() -> {
            try (Socket s = new Socket(InetAddress.getLoopbackAddress(), 7000)) {
                if (!args[0].equals("both")) {
                    s.getOutputStream().write(new byte[args[0].equals("closed") ? 1000 : 10_000_000]);
                }
                System.out.println("answer: " + s.getInputStream().read());
            } catch (Exception e) {
                System.out.println(e);
            }
        }, "client");
        client.start();
        SocketChannel s = listener.accept();
        if (args[0].equals("both")) {
            System.out.println("request: " + s.socket().getInputStream().read());
        } else if (args[0].equals("closed")) {
            InputStream in = s.socket().getInputStream();
            in.readNBytes(400);
            s.close();
        } else {
            s.configureBlocking(false);
            Selector selector = Selector.open();
            s.register(selector, 0);
            selector.select();
        }
    }
}
