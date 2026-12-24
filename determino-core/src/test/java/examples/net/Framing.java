package examples.net;

import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Length-prefixed frames over a byte stream: Netty's {@code ByteToMessageDecoder} with a
 * {@code LengthFieldBasedFrameDecoder}. Bytes are added to a cumulation buffer as they arrive, and
 * every complete frame in it is decoded. A read may end anywhere: inside the length field, inside
 * a frame, or several frames in. Hand-written decoders get this wrong in a few classic ways.
 */
public final class Framing {
    private Framing() {}

    public enum Bug {
        NONE,
        /** At most one frame decoded per read: frames that arrived together wait for more bytes that never come. */
        ONE_FRAME_PER_READ,
        /** A partial frame is thrown away at the end of each read instead of kept for the next. */
        NO_CUMULATION,
        /** The length field is read as soon as any byte has arrived. */
        HEADER_ASSUMED
    }

    static final String[] MESSAGES = {"a", "bb", "ccc"};

    /** The client sends three frames and reads one reply line per frame; the server echoes each frame's payload. */
    public static String scenario(String bug) throws Exception {
        Bug b = Bug.valueOf(bug);
        ServerSocketChannel server = ServerSocketChannel.open().bind(new InetSocketAddress(0));
        int port = ((InetSocketAddress) server.getLocalAddress()).getPort();
        List<String> decoded = new ArrayList<>();
        Thread serving = new Thread(() -> {
            try {
                serve(server, b, decoded);
            } catch (Exception e) {
                synchronized (decoded) {
                    decoded.add("server threw " + e.getClass().getSimpleName());
                    decoded.notifyAll();
                }
            }
        }, "server");
        serving.start();
        try (Socket client = new Socket("localhost", port)) {
            DataOutputStream out = new DataOutputStream(client.getOutputStream());
            for (String m : MESSAGES) {
                byte[] payload = m.getBytes(StandardCharsets.UTF_8);
                out.writeInt(payload.length);
                out.write(payload);
            }
            out.flush();
            InputStream in = client.getInputStream();
            StringBuilder replies = new StringBuilder();
            int lines = 0;
            int c;
            while (lines < MESSAGES.length && (c = in.read()) >= 0) {
                if (c == '\n') {
                    lines++;
                    replies.append(lines < MESSAGES.length ? "," : "");
                } else {
                    replies.append((char) c);
                }
            }
            serving.join();
            server.close();
            synchronized (decoded) {
                return lines == MESSAGES.length ? replies.toString() : "got " + replies + "; server " + decoded;
            }
        }
    }

    static void serve(ServerSocketChannel server, Bug bug, List<String> decoded) throws Exception {
        SocketChannel ch = server.accept();
        ch.configureBlocking(false);
        Selector selector = Selector.open();
        ch.register(selector, SelectionKey.OP_READ);
        ByteBuffer cumulation = ByteBuffer.allocate(256);
        int frames = 0;
        while (frames < MESSAGES.length) {
            selector.select();
            selector.selectedKeys().clear();
            if (ch.read(cumulation) < 0) {
                break;
            }
            cumulation.flip();
            // Decode what's complete.
            while (bug == Bug.HEADER_ASSUMED ? cumulation.remaining() >= 1 : cumulation.remaining() >= 4) {
                int length = cumulation.getInt(cumulation.position());
                if (cumulation.remaining() < 4 + length) {
                    break;
                }
                cumulation.position(cumulation.position() + 4);
                byte[] payload = new byte[length];
                cumulation.get(payload);
                String frame = new String(payload, StandardCharsets.UTF_8);
                synchronized (decoded) {
                    decoded.add(frame);
                }
                ByteBuffer reply = ByteBuffer.wrap((frame + "\n").getBytes(StandardCharsets.UTF_8));
                while (reply.hasRemaining()) {
                    ch.write(reply); // Replies are small: the connection has room for them.
                }
                frames++;
                if (bug == Bug.ONE_FRAME_PER_READ) {
                    break;
                }
            }
            if (bug == Bug.NO_CUMULATION) {
                cumulation.clear();
            } else {
                cumulation.compact();
            }
        }
        selector.close();
        ch.close();
    }
}
