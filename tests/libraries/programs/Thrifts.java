import org.apache.thrift.*;
import org.apache.thrift.protocol.*;
import org.apache.thrift.server.*;
import org.apache.thrift.transport.*;

/** A remote call written by hand, as the compiler would make it: a server with threads, its client. */
public class Thrifts {
    public static void main(String[] a) throws Exception {
        TProcessor adds = (in, out) -> {
            TMessage m = in.readMessageBegin();
            int x = in.readI32(), y = in.readI32(); in.readMessageEnd();
            out.writeMessageBegin(new TMessage(m.name, TMessageType.REPLY, m.seqid)); out.writeI32(x + y); out.writeString("by " + m.name); out.writeMessageEnd(); out.getTransport().flush();
        };
        TServerSocket t = new TServerSocket(0);
        TThreadPoolServer s = new TThreadPoolServer(new TThreadPoolServer.Args(t).processor(adds).protocolFactory(new TCompactProtocol.Factory()));
        Thread th = new Thread(s::serve); th.start();
        try (TSocket c = new TSocket("127.0.0.1", t.getServerSocket().getLocalPort())) {
            c.open();
            TProtocol p = new TCompactProtocol(c);
            for (int i = 1; i < 4; i++) {
                p.writeMessageBegin(new TMessage("add", TMessageType.CALL, i)); p.writeI32(i); p.writeI32(i * 1000); p.writeMessageEnd(); p.getTransport().flush();
                TMessage m = p.readMessageBegin(); System.out.println(m.seqid + " " + p.readI32() + " " + p.readString()); p.readMessageEnd();
            }
        }
        s.stop();
        th.join();
        System.out.println(s.isServing());
    }
}
