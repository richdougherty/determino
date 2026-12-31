import org.apache.activemq.artemis.core.config.impl.ConfigurationImpl; import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ; import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory; import jakarta.jms.*;
public class Artemis {
    public static void main(String[] a) throws Exception {
        EmbeddedActiveMQ s = new EmbeddedActiveMQ(); s.setConfiguration(new ConfigurationImpl().setPersistenceEnabled(true).setJournalDirectory("target-artemis/journal").setBindingsDirectory("target-artemis/bindings").setLargeMessagesDirectory("target-artemis/large").setPagingDirectory("target-artemis/paging").setJournalType(org.apache.activemq.artemis.core.server.JournalType.NIO).setSecurityEnabled(false).addAcceptorConfiguration("vm", "vm://0").addAcceptorConfiguration("tcp", "tcp://127.0.0.1:61617")); s.start();
        for (String url : new String[] {"vm://0", "tcp://127.0.0.1:61617"}) try (ActiveMQConnectionFactory f = new ActiveMQConnectionFactory(url); Connection c = f.createConnection()) {
            c.start(); Session x = c.createSession(true, Session.SESSION_TRANSACTED); Queue q = x.createQueue("q"); MessageProducer p = x.createProducer(q); for (int i = 0; i < 3; i++) p.send(x.createTextMessage("m" + i)); x.commit();
            MessageConsumer r = x.createConsumer(q); System.out.println(((TextMessage) r.receive(5000)).getText()); x.rollback(); for (int i = 0; i < 3; i++) { Message m = r.receive(5000); System.out.print(((TextMessage) m).getText() + (m.getJMSRedelivered() ? " again " : " ")); } x.commit(); System.out.println(r.receiveNoWait());
        } s.stop(); System.out.println("stopped"); System.exit(0);
    }
}
