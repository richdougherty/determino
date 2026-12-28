import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;

/** One thread and a selector for as many as are given: each gets back what it says. */
public class Echoes {
    public static void main(String[] args) throws Exception {
        Selector all = Selector.open();
        ServerSocketChannel door = ServerSocketChannel.open().bind(new InetSocketAddress("127.0.0.1", 0));
        door.configureBlocking(false).register(all, SelectionKey.OP_ACCEPT);
        System.out.println(((InetSocketAddress) door.getLocalAddress()).getPort());
        long bytes = 0;
        for (int left = Integer.parseInt(args[0]); left > 0; ) {
            all.select();
            for (var i = all.selectedKeys().iterator(); i.hasNext(); i.remove()) {
                SelectionKey k = i.next();
                if (k.isAcceptable()) {
                    SocketChannel c = door.accept();
                    c.configureBlocking(false).register(all, SelectionKey.OP_READ, ByteBuffer.allocate(1 << 16));
                    continue;
                }
                SocketChannel c = (SocketChannel) k.channel();
                ByteBuffer b = (ByteBuffer) k.attachment();
                int n = k.isReadable() ? c.read(b) : 0;
                bytes += Math.max(n, 0);
                if (n < 0 && b.position() == 0) {
                    c.close();
                    left--;
                    continue;
                }
                b.flip();
                c.write(b);
                b.compact();
                k.interestOps(b.position() == 0 ? SelectionKey.OP_READ
                        : b.hasRemaining() ? SelectionKey.OP_READ | SelectionKey.OP_WRITE : SelectionKey.OP_WRITE);
            }
        }
        System.out.println(bytes);
    }
}
