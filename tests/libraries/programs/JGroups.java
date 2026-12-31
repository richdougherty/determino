import org.jgroups.*; import org.jgroups.protocols.*; import org.jgroups.protocols.pbcast.*; import java.util.concurrent.*; import java.net.*;
public class JGroups {
    static JChannel channel(String name, BlockingQueue<String> got) throws Exception {
        JChannel c = new JChannel(new SHARED_LOOPBACK(), new SHARED_LOOPBACK_PING(), new MERGE3(), new FD_ALL3(), new VERIFY_SUSPECT2(), new NAKACK2(), new UNICAST3(), new STABLE(), new GMS(), new UFC(), new MFC(), new FRAG2()).name(name);
        c.setReceiver(new Receiver() { public void receive(Message m) { got.add(name + " got " + m.getObject() + " from " + m.getSrc()); } }); return c.connect("cluster");
    }
    public static void main(String[] a) throws Exception {
        BlockingQueue<String> one = new LinkedBlockingQueue<>(), two = new LinkedBlockingQueue<>(); JChannel x = channel("x", one), y = channel("y", two);
        while (x.getView().size() < 2) Thread.sleep(10); System.out.println(x.getView().size() + " " + y.getView().getCoord());
        x.send(null, "to all"); System.out.println(one.take() + "; " + two.take()); y.send(x.getAddress(), "to one"); System.out.println(one.take()); y.close(); while (x.getView().size() > 1) Thread.sleep(10); System.out.println(x.getView().getMembers()); x.close();
    }
}
