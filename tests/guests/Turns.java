import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.concurrent.locks.LockSupport;

/** Three threads that say their names three times each, or, with an argument, one that asks a socket again and again. */
public class Turns {
    static volatile boolean go;

    static void says() {
        while (!go) LockSupport.park();
        String name = Thread.currentThread().getName();
        for (int i = 0; i < 3; i++) {
            System.out.print(name);
            for (int n = 0; n < 200; n++) Thread.onSpinWait();
        }
    }

    static void asks() throws Exception {
        try (var server = ServerSocketChannel.open().bind(new InetSocketAddress("localhost", 0));
             var out = SocketChannel.open(server.getLocalAddress());
             var in = server.accept()) {
            in.configureBlocking(false);
            out.write(ByteBuffer.wrap(new byte[] {7}));
            var room = ByteBuffer.allocate(8);
            int asked = 1;
            while (in.read(room) == 0) asked++;
            System.out.println(room.get(0) + (asked == 1 ? " at once" : " later"));
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            asks();
            return;
        }
        Thread[] all = {new Thread(Turns::says, "a"), new Thread(Turns::says, "b"), new Thread(Turns::says, "c")};
        for (Thread t : all) t.start();
        go = true;
        for (Thread t : all) LockSupport.unpark(t);
    }
}
