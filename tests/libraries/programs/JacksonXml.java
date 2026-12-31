import com.fasterxml.jackson.dataformat.xml.*;
import com.fasterxml.jackson.dataformat.xml.annotation.*;
import java.util.*;

public class JacksonXml {
    @JacksonXmlRootElement(localName = "shop") public static class Shop { @JacksonXmlProperty(isAttribute = true) public String name; @JacksonXmlElementWrapper(useWrapping = false) public List<Integer> n; public Map<String, String> m; }
    public static void main(String[] a) throws Exception {
        XmlMapper x = new XmlMapper();
        Shop s = new Shop(); s.name = "a<b"; s.n = List.of(1, 2, 3); s.m = new TreeMap<>(Map.of("k", "v", "l", ""));
        String t = x.writerWithDefaultPrettyPrinter().writeValueAsString(s);
        System.out.println(t);
        Shop b = x.readValue(t, Shop.class);
        System.out.println(b.name + b.n + b.m);
        System.out.println(x.readTree("<r><a>1</a><a>2</a><b c='3'/></r>"));
    }
}
