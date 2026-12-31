import com.google.gson.*; import com.google.gson.reflect.TypeToken; import java.util.*;
public class Gson {
    static class Bean { String name = "n"; int[] is = {1, 2}; Map<String, Double> m = new TreeMap<>(Map.of("k", 0.5)); transient int no = 9; }
    public static void main(String[] a) {
        com.google.gson.Gson g = new GsonBuilder().create(); System.out.println(g.toJson(new Bean()));
        Bean b = g.fromJson("{\"name\":\"x\",\"is\":[7],\"m\":{\"z\":1}}", Bean.class); System.out.println(b.name + Arrays.toString(b.is) + b.m);
        List<Map<String, Integer>> l = g.fromJson("[{\"a\":1},{\"b\":2}]", new TypeToken<List<Map<String, Integer>>>() { }.getType()); System.out.println(l);
        try { g.fromJson("[1,", int[].class); } catch (JsonParseException e) { System.out.println(e.getClass().getSimpleName()); }
    }
}
