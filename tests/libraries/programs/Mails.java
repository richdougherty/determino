import com.icegreen.greenmail.util.*;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import java.util.*;

/** A mail server for tests: a letter with an attachment by SMTP, fetched by IMAP. */
public class Mails {
    public static void main(String[] a) throws Exception {
        GreenMail g = new GreenMail(new ServerSetup[] {new ServerSetup(0, "127.0.0.1", "smtp"), new ServerSetup(0, "127.0.0.1", "imap")});
        g.start();
        g.setUser("ann@x.org", "ann", "secret");
        Session s = g.getSmtp().createSession();
        MimeMessage m = new MimeMessage(s);
        m.setFrom("bob@x.org"); m.setRecipients(Message.RecipientType.TO, "ann@x.org"); m.setSubject("Grüße", "UTF-8");
        MimeBodyPart t = new MimeBodyPart(); t.setText("hello ü", "UTF-8");
        MimeBodyPart f = new MimeBodyPart(); f.setFileName("a.bin"); f.setContent(new byte[3000], "application/octet-stream");
        m.setContent(new MimeMultipart(t, f));
        Transport.send(m);
        System.out.println(g.waitForIncomingEmail(5000, 1));
        try (Store i = g.getImap().createStore()) {
            i.connect("ann", "secret");
            Folder in = i.getFolder("INBOX"); in.open(Folder.READ_WRITE);
            Message r = in.getMessage(1);
            MimeMultipart p = (MimeMultipart) r.getContent();
            System.out.println(in.getMessageCount() + " " + r.getSubject() + " " + p.getBodyPart(0).getContent() + " " + p.getBodyPart(1).getFileName() + " " + p.getBodyPart(1).getInputStream().readAllBytes().length);
            r.setFlag(Flags.Flag.DELETED, true); in.close(true);
        }
        System.out.println(g.getReceivedMessages().length);
        g.stop();
        System.exit(0);
    }
}
