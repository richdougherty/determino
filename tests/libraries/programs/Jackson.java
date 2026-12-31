import com.fasterxml.jackson.databind.*; import java.util.*;
public class Jackson {
    public record Point(int x, int y) { }
    public static class Bean { public String name = "n"; public List<Point> points = List.of(new Point(1, 2)); private double d = 1.5; public double getD() { return d; } public void setD(double v) { d = v; } }
    public static void main(String[] a) throws Exception {
        ObjectMapper m = new ObjectMapper(); String s = m.writeValueAsString(new Bean()); System.out.println(s);
        Bean b = m.readValue("{\"name\":\"\\u00e9\",\"points\":[{\"x\":3,\"y\":4}],\"d\":2.25}", Bean.class); System.out.println(b.name.length() + " " + b.points + " " + b.getD());
        JsonNode n = m.readTree("{\"a\":[1,2,{\"b\":null}]}"); System.out.println(n.at("/a/1").asInt() + " " + n.path("a").size() + " " + n);
        try { m.readValue("{\"zz\":1}", Bean.class); } catch (com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException e) { System.out.println(e.getPropertyName()); }
    }
}
