package examples.threads;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.Pipe;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A thread writes a plain field and then does something that another can learn of without waiting: it ends, it interrupts the
 * other, it sends. Who has learned of it sees the field: each of these is a volatile read, or a call that no load moves above.
 */
public class LearnsOfAnother {
    private static int written;

    private interface Act {
        void run() throws Exception;
    }

    private static Thread writeThen(Act act) {
        Thread t = new Thread(() -> {
            written = 1;
            try {
                act.run();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        t.start();
        return t;
    }

    private static int read() {
        return written;
    }

    /** As {@link #run}, by a thread that has read the field before, in the same place: what a compiler keeps in a register. */
    public static String again(String by) throws Exception {
        written = 0;
        Thread main = Thread.currentThread();
        Thread t = writeThen(by.equals("isInterrupted") ? main::interrupt : () -> {});
        int before = read();
        boolean learned =
                switch (by) {
                    case "isAlive" -> !t.isAlive();
                    case "getState" -> t.getState() == Thread.State.TERMINATED;
                    case "isInterrupted" -> main.isInterrupted();
                    default -> throw new IllegalArgumentException(by);
                };
        return learned ? before + " then " + read() : "early";
    }

    /** What the main thread reads once it has learned; {@code early} if it asked too soon. */
    public static String run(String by) throws Exception {
        written = 0;
        Thread main = Thread.currentThread();
        ByteBuffer one = ByteBuffer.allocate(1);
        boolean learned =
                switch (by) {
                    case "isAlive" -> !writeThen(() -> {}).isAlive();
                    case "join" -> writeThen(() -> {}).join(Duration.ZERO);
                    case "getState" -> writeThen(() -> {}).getState() == Thread.State.TERMINATED;
                    case "getThreadGroup" -> {
                        Thread t = writeThen(() -> {});
                        Thread.yield(); // Asking for the group is no step.
                        yield t.getThreadGroup() == null;
                    }
                    case "isInterrupted" -> {
                        writeThen(main::interrupt);
                        yield main.isInterrupted();
                    }
                    case "interrupted" -> {
                        writeThen(main::interrupt);
                        yield Thread.interrupted();
                    }
                    case "pipe" -> {
                        Pipe p = Pipe.open();
                        p.source().configureBlocking(false);
                        writeThen(() -> p.sink().write(ByteBuffer.allocate(1)));
                        yield p.source().read(one) == 1;
                    }
                    case "accept" -> {
                        ServerSocketChannel s = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                        s.configureBlocking(false);
                        writeThen(() -> SocketChannel.open(s.getLocalAddress()));
                        yield s.accept() != null;
                    }
                    case "socket" -> {
                        ServerSocketChannel s = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                        SocketChannel c = SocketChannel.open(s.getLocalAddress());
                        SocketChannel accepted = s.accept();
                        accepted.configureBlocking(false);
                        writeThen(() -> c.write(ByteBuffer.allocate(1)));
                        yield accepted.read(one) == 1;
                    }
                    case "datagram" -> {
                        DatagramChannel d = DatagramChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
                        d.configureBlocking(false);
                        writeThen(() -> DatagramChannel.open().send(ByteBuffer.allocate(1), d.getLocalAddress()));
                        yield d.receive(one) != null;
                    }
                    case "text" -> {
                        ConcurrentHashMap<String, String> m = new ConcurrentHashMap<>();
                        writeThen(() -> m.put("a", "b"));
                        yield String.valueOf(m).equals("{a=b}");
                    }
                    default -> throw new IllegalArgumentException(by);
                };
        return learned ? "" + written : "early";
    }
}
