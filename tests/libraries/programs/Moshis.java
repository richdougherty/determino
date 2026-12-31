import com.squareup.moshi.*; import java.util.*;
public class Moshis {
    static class Card { String rank; char suit; List<Integer> n = List.of(); transient int not = 4; }
    static class Suits { @ToJson String to(Color c) { return c.name().toLowerCase(); } @FromJson Color from(String s) { return Color.valueOf(s.toUpperCase()); } } enum Color { RED, BLACK } static class Pair { Color a, b; }
    public static void main(String[] x) throws Exception {
        Moshi m = new Moshi.Builder().add(new Suits()).build(); Card c = m.adapter(Card.class).fromJson("{\"rank\":\"4\",\"suit\":\"H\",\"n\":[1,2],\"more\":{}}"); System.out.println(c.rank + c.suit + c.n + c.not); System.out.println(m.adapter(Card.class).indent(" ").toJson(c));
        Pair p = m.adapter(Pair.class).fromJson("{\"a\":\"red\",\"b\":\"black\"}"); System.out.println(p.a + " " + m.adapter(Pair.class).toJson(p)); try { m.adapter(Types.newParameterizedType(List.class, Integer.class)).fromJson("[1,\"x\"]"); } catch (JsonDataException e) { System.out.println(e.getMessage()); }
    }
}
