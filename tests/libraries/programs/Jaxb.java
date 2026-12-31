import jakarta.xml.bind.*;
import jakarta.xml.bind.annotation.*;
import java.io.*;
import java.util.*;

public class Jaxb {
    @XmlRootElement(name = "order") @XmlAccessorType(XmlAccessType.FIELD) public static class Order { @XmlAttribute int id; @XmlElementWrapper(name = "lines") @XmlElement(name = "line") List<Line> lines = new ArrayList<>(); }
    @XmlAccessorType(XmlAccessType.FIELD) public static class Line { String what; double price; public Line() { } Line(String w, double p) { what = w; price = p; } }
    public static void main(String[] a) throws Exception {
        JAXBContext c = JAXBContext.newInstance(Order.class);
        Order o = new Order(); o.id = 7; o.lines.add(new Line("tea & milk", 2.5)); o.lines.add(new Line("ü", 1));
        Marshaller m = c.createMarshaller(); m.setProperty(Marshaller.JAXB_FORMATTED_OUTPUT, true);
        StringWriter w = new StringWriter(); m.marshal(o, w);
        System.out.println(w);
        Order b = (Order) c.createUnmarshaller().unmarshal(new StringReader(w.toString()));
        System.out.println(b.id + " " + b.lines.get(1).what + b.lines.get(0).price);
        try { c.createUnmarshaller().unmarshal(new StringReader("<x/>")); } catch (UnmarshalException e) { System.out.println("UnmarshalException"); }
    }
}
