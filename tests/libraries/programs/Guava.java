import com.google.common.base.*; import com.google.common.cache.*; import com.google.common.collect.*; import com.google.common.eventbus.*; import com.google.common.hash.Hashing;
import java.nio.charset.StandardCharsets;
public class Guava {
    public static class Hears { int sum; @Subscribe public void on(Integer i) { sum += i; } }
    public static void main(String[] a) throws Exception {
        System.out.println(Joiner.on('|').skipNulls().join("a", null, "b") + " " + Splitter.on(',').trimResults().splitToList("x, y ,z"));
        System.out.println(ImmutableMap.of("one", 1, "two", 2) + " " + ImmutableSortedSet.of(3, 1, 2) + " " + HashBiMap.create(ImmutableMap.of("k", "v")).inverse());
        Multimap<String, Integer> m = ArrayListMultimap.create(); m.put("p", 1); m.put("p", 2); System.out.println(m + " " + HashMultiset.create(java.util.List.of("q", "q")).count("q"));
        LoadingCache<Integer, Integer> c = CacheBuilder.newBuilder().maximumSize(2).recordStats().build(CacheLoader.from(i -> i * i)); System.out.println(c.get(7) + " " + c.get(7) + " " + c.stats().hitCount());
        System.out.println(Hashing.sha256().hashString("determined", StandardCharsets.UTF_8) + " " + Hashing.murmur3_32_fixed().hashInt(5));
        EventBus b = new EventBus(); Hears h = new Hears(); b.register(h); b.post(4); b.post(5); System.out.println(h.sum);
    }
}
