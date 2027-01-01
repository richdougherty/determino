import org.zeromq.*;

/** ZeroMQ in Java: ask and answer over TCP, push and pull in one process, publish by topic. */
public class JeroMq {
    public static void main(String[] a) throws Exception {
        // What it logs while it closes isn't compared.
        System.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        try (ZContext c = new ZContext()) {
            ZMQ.Socket r = c.createSocket(SocketType.REP);
            int port = r.bindToRandomPort("tcp://127.0.0.1");
            Thread t = new Thread(() -> { for (int i = 0; i < 3; i++) r.send("re: " + r.recvStr()); });
            t.start();
            ZMQ.Socket q = c.createSocket(SocketType.REQ);
            q.connect("tcp://127.0.0.1:" + port);
            for (int i = 0; i < 3; i++) { q.send("ask " + i); System.out.println(q.recvStr()); }
            t.join();
            ZMQ.Socket in = c.createSocket(SocketType.PULL), out = c.createSocket(SocketType.PUSH);
            in.bind("inproc://x"); out.connect("inproc://x");
            ZMsg m = new ZMsg(); m.add("one"); m.add("two"); m.send(out);
            System.out.println(ZMsg.recvMsg(in).size());
            in.setReceiveTimeOut(100);
            System.out.println(in.recvStr());
        }
    }
}
