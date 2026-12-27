// flags: ; seconds: 120
import java.io.*; import java.net.*; import java.nio.ByteBuffer; import java.nio.channels.*; import java.util.concurrent.*;
/**
 * SO_LINGER with a time, and bytes that the other end hasn't taken. How long does close take, what does it throw, and what does the other end get
 * when it reads at last? "Late" reads begin after the time is over, "soon" ones 400 ms after the close began.
 */
public class Linger {
    interface Act { void run() throws Exception; }
    static ServerSocketChannel server;
    static int filled;

    public static void main(String[] a) throws Exception {
        server = ServerSocketChannel.open();
        server.setOption(StandardSocketOptions.SO_RCVBUF, 8192).bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        try (Socket s = new Socket()) { s.setSoLinger(true, 2); System.out.println("asked for 2, told " + s.getSoLinger()); }
        catch (Exception e) { System.out.println("asked for 2: " + e); }
        for (int n : new int[] {1, 32767, 32768, 65535, 100000}) {
            try (Socket s = new Socket(server.socket().getInetAddress(), server.socket().getLocalPort()); SocketChannel o = server.accept()) {
                s.setSoLinger(true, n); System.out.print("asked for " + n + ", told " + s.getSoLinger() + "; "); s.setSoLinger(false, 0);
            } catch (Exception e) { System.out.print("asked for " + n + ": " + e + "; "); }
        }
        System.out.println();
        for (int linger : new int[] {-1, 0, 2}) {
            for (boolean soon : new boolean[] {false, true}) {
                socket("Socket", linger, soon, false, false);
                channel("SocketChannel, blocking", linger, soon, true, false);
                channel("SocketChannel, not blocking", linger, soon, false, false);
            }
        }
        channel("SocketChannel, not blocking, registered, then a select", 2, false, false, true);
        socket("Socket after a read with a time limit", 2, false, true, false);
        socket("Socket, closed in a virtual thread that used it", 2, false, false, true);
        reading("Socket closed while another thread reads it", 2);
        nothing("nothing unsent, the other end stays open", 2);
        nothing("nothing unsent, the other end stays open", 30);
        System.exit(0);
    }

    static Socket connect(int linger) throws Exception {
        Socket s = new Socket(); s.setSendBufferSize(1 << 18);
        s.connect(server.getLocalAddress());
        if (linger >= 0) s.setSoLinger(true, linger);
        return s;
    }

    static void socket(String what, int linger, boolean soon, boolean timed, boolean virtual) throws Exception {
        Socket s = connect(linger); SocketChannel o = server.accept();
        Callable<String> c = () -> {
            if (timed) { s.setSoTimeout(10); try { s.getInputStream().read(); } catch (SocketTimeoutException e) { } }
            // As much as it takes at once: a write that waits is left to its thread, and none is begun after it.
            filled = 150_000; Thread w = new Thread(() -> { try { s.getOutputStream().write(new byte[filled]); } catch (IOException e) { } });
            if (virtual) s.getOutputStream().write(new byte[filled]); else { w.start(); w.join(1000); if (w.isAlive()) return "the write didn't fit"; }
            return close(s::close);
        };
        report(what, linger, soon, o, c, virtual);
    }

    static void channel(String what, int linger, boolean soon, boolean blocking, boolean registered) throws Exception {
        SocketChannel s = SocketChannel.open(); s.setOption(StandardSocketOptions.SO_SNDBUF, 1 << 18); s.connect(server.getLocalAddress());
        if (linger >= 0) s.setOption(StandardSocketOptions.SO_LINGER, linger);
        SocketChannel o = server.accept(); s.configureBlocking(false);
        filled = 0; for (int n; (n = s.write(ByteBuffer.allocate(150_000 - filled))) > 0; ) filled += n;
        Selector z = registered ? Selector.open() : null;
        if (registered) s.register(z, SelectionKey.OP_READ);
        if (blocking) s.configureBlocking(true);
        report(what, linger, soon, o, () -> close(s::close) + (registered ? ", the select: " + close(() -> z.selectNow()) : ""), false);
    }

    static String close(Act close) {
        long t = System.nanoTime(); String how = "returned";
        try { close.run(); } catch (Throwable e) { how = "threw " + e; }
        return how + " after " + tenths(t) + " s";
    }

    static String tenths(long since) { return String.valueOf(Math.round((System.nanoTime() - since) / 1e8) / 10.0); }

    static void report(String what, int linger, boolean soon, SocketChannel o, Callable<String> close, boolean virtual) throws Exception {
        FutureTask<String> f = new FutureTask<>(close);
        if (virtual) Thread.ofVirtual().start(f); else new Thread(f).start();
        Thread.sleep(soon ? 400 : 2700);
        String early = f.isDone() ? "" : " (was still in close when the reads began)";
        long got = 0; String end;
        o.socket().setSoTimeout(1500);
        try { byte[] b = new byte[4096]; InputStream in = o.socket().getInputStream(); for (int n; (n = in.read(b)) >= 0; ) got += n; end = "the end"; }
        catch (IOException e) { end = e.getMessage(); }
        String closed; try { closed = f.get(8, TimeUnit.SECONDS); } catch (TimeoutException e) { closed = "still closing after 8 s more"; }
        System.out.println(what + ", linger " + linger + ", reads " + (soon ? "soon" : "late") + ": close " + closed + early + "; the other read "
                + (got == filled ? "all" : got < filled ? got + " of " + filled : got + "?") + ", then " + end);
        o.close();
    }

    /** Who waits: the thread that closes, or the one that sat in a read? */
    static void reading(String what, int linger) throws Exception {
        Socket s = connect(linger); SocketChannel o = server.accept(); filled = 150_000;
        s.getOutputStream().write(new byte[filled]);
        FutureTask<String> read = new FutureTask<>(() -> { String r; try { r = "read " + s.getInputStream().read(); } catch (IOException e) { r = e.toString(); } return r; });
        long t = System.nanoTime(); String[] when = new String[1];
        new Thread(() -> { read.run(); when[0] = tenths(t); }).start(); Thread.sleep(300);
        report(what + " (from 0.3 s on)", linger, false, o, () -> close(s::close), false);
        System.out.println("    the reader: " + read.get(9, TimeUnit.SECONDS) + " at " + when[0] + " s");
    }

    static void nothing(String what, int linger) throws Exception {
        Socket s = connect(linger); SocketChannel o = server.accept();
        s.getOutputStream().write(new byte[10]); Thread.sleep(100);
        System.out.println(what + ", linger " + linger + ": close " + close(s::close));
        o.close();
    }
}
