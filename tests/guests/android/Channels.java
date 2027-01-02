import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Callable;

/**
 * Channels to and from sockets, and the sockets of java.net. What is expected is determino's own output, compared with the
 * sources of the class library: the machine that the others were recorded on has no IPv6, which Android's channels need.
 */
public class Channels {
    interface Part {
        void run() throws Throwable;
    }

    static InetAddress here;

    static InetSocketAddress at(int port) {
        return new InetSocketAddress(here, port);
    }

    static ByteBuffer bytes(String s) {
        return ByteBuffer.wrap(s.getBytes(StandardCharsets.US_ASCII));
    }

    static String text(ByteBuffer b) {
        b.flip();
        return StandardCharsets.US_ASCII.decode(b).toString();
    }

    static void say(String name, Callable<Object> c) {
        try {
            System.out.println(name + ": " + c.call());
        } catch (Throwable e) {
            System.out.println(name + " ! " + e);
        }
    }

    static void part(String name, Part p) {
        System.out.println("-- " + name);
        try {
            p.run();
        } catch (Throwable e) {
            System.out.println("failed: " + e);
        }
    }

    /** Runs it in a thread of its own, and then something else once that waits. */
    static void meanwhile(Part waits, Part does) throws Throwable {
        Thread t = new Thread(() -> part("waits", waits));
        t.start();
        Thread.sleep(50);
        does.run();
        t.join();
    }

    static void streams() throws Throwable {
        ServerSocketChannel s = ServerSocketChannel.open();
        say("unbound", () -> s.getLocalAddress() + " " + s.isOpen());
        say("accept unbound", s::accept);
        s.bind(at(7001));
        say("bound", s::getLocalAddress);
        say("bound again", () -> s.bind(at(7002)));
        say("taken", () -> ServerSocketChannel.open().bind(at(7001)));
        SocketChannel c = SocketChannel.open();
        say("not connected", () -> c.read(ByteBuffer.allocate(1)));
        say("connects", () -> c.connect(at(7001)) + " " + c.isConnected() + " " + c.getRemoteAddress());
        SocketChannel d = s.accept();
        say("accepted", () -> d.getLocalAddress() + " " + d.getRemoteAddress().equals(c.getLocalAddress()));
        d.socket().setOOBInline(true);
        c.write(bytes("ab"));
        c.socket().sendUrgentData('!');
        c.write(new ByteBuffer[] {bytes("cd"), ByteBuffer.allocateDirect(2)});
        ByteBuffer b = ByteBuffer.allocate(16);
        while (b.position() < 7) {
            d.read(b);
        }
        say("read", () -> text(b).replace('\0', '0'));
        c.shutdownOutput();
        say("the end", () -> d.read(ByteBuffer.allocate(4)));
        say("write after", () -> c.write(ByteBuffer.allocate(1)));
        say("options", () -> {
            SocketOption<Boolean> at_once = StandardSocketOptions.TCP_NODELAY;
            return c.getOption(at_once) + " " + c.setOption(at_once, true).getOption(at_once) + " "
                    + c.getOption(StandardSocketOptions.SO_LINGER);
        });
        d.write(bytes("back"));
        d.close();
        ByteBuffer e = ByteBuffer.allocateDirect(8);
        while (c.read(e) >= 0) {
        }
        say("back", () -> text(e));
        say("closed", () -> d.read(ByteBuffer.allocate(1)));
        say("refused", () -> SocketChannel.open(at(7009)));
        meanwhile(s::accept, s::close);
    }

    static void withoutWaiting() throws Throwable {
        ServerSocketChannel s = ServerSocketChannel.open().bind(at(7011));
        SocketChannel c = SocketChannel.open(at(7011)), d = s.accept();
        c.configureBlocking(false);
        say("nothing", () -> c.read(ByteBuffer.allocate(4)));
        say("nothing in parts", () -> c.read(new ByteBuffer[] {ByteBuffer.allocate(4)}));
        Pipe p = Pipe.open();
        p.source().configureBlocking(false);
        p.sink().configureBlocking(false);
        say("nothing in a pipe", () -> p.source().read(ByteBuffer.allocate(4)));
        say("a full pipe", () -> {
            int n, all = 0;
            while ((n = p.sink().write(ByteBuffer.allocate(4096))) > 0) {
                all += n;
            }
            return all + " " + n;
        });
        Pipe q = Pipe.open();
        Thread t = new Thread(() -> say("interrupted", () -> q.source().read(ByteBuffer.allocate(1))));
        t.start();
        Thread.sleep(50);
        t.interrupt();
        t.join();
        say("open still", () -> q.source().isOpen() + " " + q.sink().isOpen());
    }

    static void selector() throws Throwable {
        Selector l = Selector.open();
        ServerSocketChannel s = ServerSocketChannel.open();
        s.configureBlocking(false);
        s.bind(at(7003)).register(l, SelectionKey.OP_ACCEPT, "server");
        say("nothing", () -> l.selectNow() + " " + s.accept());
        SocketChannel c = SocketChannel.open();
        c.configureBlocking(false);
        c.connect(at(7003));
        c.register(l, SelectionKey.OP_CONNECT, "client");
        Set<String> seen = new TreeSet<>();
        for (int n = 0; n < 4;) {
            l.select();
            for (Iterator<SelectionKey> i = l.selectedKeys().iterator(); i.hasNext(); n++) {
                SelectionKey k = i.next();
                i.remove();
                String got = "";
                if (k.isAcceptable()) {
                    SocketChannel x = s.accept();
                    x.configureBlocking(false);
                    x.register(l, SelectionKey.OP_READ, "peer");
                } else if (k.isConnectable()) {
                    c.finishConnect();
                    c.write(bytes("hi"));
                    k.interestOps(SelectionKey.OP_READ);
                } else {
                    ByteBuffer b = ByteBuffer.allocate(9);
                    SocketChannel x = (SocketChannel) k.channel();
                    x.read(b);
                    got = " " + text(b);
                    if (k.attachment().equals("peer")) {
                        x.write(bytes("yo"));
                    }
                }
                seen.add(k.attachment() + " " + k.readyOps() + got);
            }
        }
        System.out.println(seen);
        new Thread(l::wakeup).start();
        say("woken", l::select);
        l.close();
        say("closed", l::select);
    }

    static void datagrams() throws Throwable {
        DatagramChannel x = DatagramChannel.open().bind(at(7004));
        DatagramChannel y = DatagramChannel.open(StandardProtocolFamily.INET).bind(at(7005));
        y.send(bytes("dgram"), at(7004));
        ByteBuffer b = ByteBuffer.allocate(3);
        say("from", () -> x.receive(b) + " " + text(b));
        x.connect(at(7005));
        say("connected", () -> x.write(bytes("more")) + " " + x.getRemoteAddress());
        b.clear();
        say("the other", () -> y.receive(b) + " " + text(b));
        y.close();
        x.write(bytes("?"));
        say("nobody there", () -> x.read(ByteBuffer.allocate(1)));
        // One that isn't in a group itself hears nothing of it, as Java wants it; the one that is does.
        MulticastSocket in = new MulticastSocket(7020), out = new MulticastSocket(7020);
        InetAddress group = InetAddress.getByAddress(new byte[] {(byte) 230, 0, 0, 1});
        in.joinGroup(group);
        in.setSoTimeout(50);
        out.setSoTimeout(50);
        out.send(new DatagramPacket(new byte[3], 3, group, 7020));
        DatagramPacket p = new DatagramPacket(new byte[9], 9);
        say("in the group", () -> {
            in.receive(p);
            return p.getLength();
        });
        say("not in it", () -> {
            out.receive(p);
            return p.getLength();
        });
        say("hops", () -> in.getTimeToLive() + " " + in.getLoopbackMode());
    }

    static void sockets() throws Throwable {
        ServerSocket s = new ServerSocket(7030, 1, here);
        Socket c = new Socket(here, 7030), d = s.accept();
        say("socket", () -> d.getInetAddress() + " " + d.getLocalPort());
        meanwhile(() -> c.getInputStream().read(), c::close);
        Socket e = new Socket(here, 7030), f = s.accept();
        f.setSoLinger(true, 0);
        f.close();
        say("read after a reset", () -> e.getInputStream().read());
        say("write after a reset", () -> {
            e.getOutputStream().write(1);
            return "written";
        });
        meanwhile(s::accept, s::close);
    }

    static void addresses() throws Throwable {
        ServerSocketChannel s = ServerSocketChannel.open().bind(new InetSocketAddress(7007));
        SocketChannel c = SocketChannel.open(at(7007)), d = s.accept();
        System.out.println(s.getLocalAddress() + " " + d.getLocalAddress());
        InetSocketAddress six = new InetSocketAddress(InetAddress.getByName("::1"), 7008);
        ServerSocketChannel t = ServerSocketChannel.open().bind(six);
        SocketChannel e = SocketChannel.open(six), f = t.accept();
        System.out.println(t.getLocalAddress() + " " + f.getLocalAddress());
    }

    public static void main(String[] args) throws Throwable {
        here = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        part("streams", Channels::streams);
        part("without waiting", Channels::withoutWaiting);
        part("selector", Channels::selector);
        part("datagrams", Channels::datagrams);
        part("sockets", Channels::sockets);
        part("addresses", Channels::addresses);
    }
}
