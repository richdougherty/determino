import java.io.StringReader;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;

/** Two threads parse with one parser, which is not made for that. The JDK's parser is in a package that begins with com.sun. */
public class SharedParser {
    static DocumentBuilder parser;

    static void parse(String order) {
        try {
            parser.parse(new InputSource(new StringReader(order)));
        } catch (Exception e) {
            System.out.println(e);
        }
    }

    public static void main(String[] args) throws Exception {
        parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
        new Thread(() -> parse("<order/>"), "first").start();
        new Thread(() -> parse("<order/>"), "second").start();
    }
}
