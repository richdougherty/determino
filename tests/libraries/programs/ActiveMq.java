import jakarta.jms.*;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.broker.BrokerService;

/** A broker with its store in memory, and a client over TCP: a queue, a topic, a transaction taken back. */
public class ActiveMq {
    public static void main(String[] a) throws Exception {
        BrokerService b = new BrokerService();
        b.setUseJmx(false); b.setPersistent(false); b.setDataDirectory(java.nio.file.Files.createTempDirectory("amq").toString());
        String at = b.addConnector("tcp://127.0.0.1:0").getPublishableConnectString();
        b.start(); b.waitUntilStarted();
        at = b.getTransportConnectors().get(0).getPublishableConnectString();
        Connection c = new ActiveMQConnectionFactory(at).createConnection(); c.start();
        Session s = c.createSession(false, Session.AUTO_ACKNOWLEDGE);
        Queue q = s.createQueue("q");
        MessageProducer p = s.createProducer(q);
        for (int i = 0; i < 3; i++) { TextMessage m = s.createTextMessage("m" + i); m.setIntProperty("n", i); p.send(m); }
        MessageConsumer only = s.createConsumer(q, "n = 1");
        System.out.println(((TextMessage) only.receive()).getText()); only.close();
        Session t = c.createSession(true, Session.SESSION_TRANSACTED);
        MessageConsumer k = t.createConsumer(q);
        System.out.println(((TextMessage) k.receive()).getText()); t.rollback();
        Message again = k.receive(); System.out.println(((TextMessage) again).getText() + " " + again.getJMSRedelivered());
        System.out.println(((TextMessage) k.receive()).getText()); t.commit();
        System.out.println(k.receive(200));
        c.close(); b.stop(); b.waitUntilStopped();
        System.exit(0);
    }
}
