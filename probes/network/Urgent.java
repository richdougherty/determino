// flags: ; seconds: 60
import java.io.*; import java.net.*; import java.nio.ByteBuffer; import java.nio.channels.*; import java.util.*;
/** Socket.sendUrgentData: which bytes the other end reads, in which reads, with OOBINLINE off and on; what available and a selector say. */
public class Urgent {
    static ServerSocketChannel server;
    static Socket out; static SocketChannel in;

    public static void main(String[] a) throws Exception {
        server = ServerSocketChannel.open().bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        String[] ways = {"!A", "a!A", "!Ab", "a!Ab", "!A!B", "a!A!Bc", "a!Ab!Bc", "a!A.b!Bc", "!A.!B.!C", "a!A|"};
        for (boolean inline : new boolean[] {false, true}) {
            System.out.println("OOBINLINE " + inline + ". Sent (!X: X is urgent, a dot: a rest, a bar: the output is shut): what the reads gave");
            for (String way : ways) {
                System.out.println("  " + way + ": all sent before the first read: " + run(way, inline, false, false) + "; each part read as it comes: " + run(way, inline, true, false)
                        + "; one byte a read: " + run(way, inline, false, true));
            }
            select(inline);
        }
        connect(true); in.close(); Thread.sleep(200);
        System.out.println("The other end closed, then urgent bytes: " + urgent() + ", " + urgent() + "; and one that was reset: " + reset());
        connect(true); in.shutdownInput(); Thread.sleep(100);
        System.out.println("The other end shut its input, then urgent bytes: " + urgent() + ", " + urgent());
        connect(false); in.setOption(StandardSocketOptions.SO_RCVBUF, 8192); out.setSendBufferSize(65536);
        SocketChannel c = SocketChannel.open(server.getLocalAddress()); SocketChannel d = server.accept(); c.configureBlocking(false);
        while (c.write(ByteBuffer.allocate(65536)) > 0) { }
        String full; try { c.socket().sendUrgentData('X'); full = "sent"; } catch (IOException e) { full = e.toString(); }
        System.out.println("The room for sending is full, not blocking: " + full);
        c.close(); d.close();
        System.exit(0);
    }

    static void connect(boolean inline) throws Exception {
        out = new Socket(); out.setTcpNoDelay(true); out.connect(server.getLocalAddress()); in = server.accept(); in.socket().setOOBInline(inline);
    }

    static String urgent() { try { out.sendUrgentData('X'); Thread.sleep(100); return "sent"; } catch (Exception e) { return e.toString(); } }

    static String reset() throws Exception { connect(true); in.socket().setSoLinger(true, 0); in.close(); Thread.sleep(200); return urgent() + ", " + urgent(); }

    static String run(String way, boolean inline, boolean each, boolean single) throws Exception {
        connect(inline); StringBuilder got = new StringBuilder(); in.socket().setSoTimeout(60);
        for (int i = 0; i < way.length(); i++) {
            char ch = way.charAt(i);
            if (ch == '.') { Thread.sleep(20); continue; }
            if (ch == '|') out.shutdownOutput();
            else if (ch == '!') out.sendUrgentData(way.charAt(++i));
            else out.getOutputStream().write(ch);
            if (each) { Thread.sleep(10); got.append(read(single)).append(' '); }
        }
        if (!each) { Thread.sleep(30); got.append(read(single)); }
        out.close(); in.close();
        return got.toString().trim();
    }

    static String read(boolean single) throws IOException {
        StringBuilder sb = new StringBuilder(); byte[] b = new byte[single ? 1 : 64]; InputStream s = in.socket().getInputStream();
        sb.append("(available ").append(s.available()).append(")");
        try { for (int n; ; ) { n = s.read(b); if (n < 0) { sb.append(" end"); break; } sb.append(" [").append(new String(b, 0, n)).append("]"); } }
        catch (SocketTimeoutException e) { sb.append(" waits"); } catch (IOException e) { sb.append(" ").append(e); }
        return sb.toString();
    }

    static void select(boolean inline) throws Exception {
        for (String way : new String[] {"!A", "a!A"}) {
            connect(inline); in.configureBlocking(false); Selector z = Selector.open(); in.register(z, SelectionKey.OP_READ);
            for (int i = 0; i < way.length(); i++) if (way.charAt(i) == '!') out.sendUrgentData(way.charAt(++i)); else out.getOutputStream().write(way.charAt(i));
            Thread.sleep(50); StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                int n = z.select(100); z.selectedKeys().clear(); ByteBuffer b = ByteBuffer.allocate(64); int r = in.read(b);
                sb.append(" select ").append(n).append(", read ").append(r).append(r > 0 ? " [" + new String(b.array(), 0, r) + "]" : "").append(";");
            }
            System.out.println("  with a selector, " + way + ":" + sb); z.close(); out.close(); in.close();
        }
    }
}
