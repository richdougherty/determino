import com.github.benmanes.caffeine.cache.*;
public class Caffeine {
    public static void main(String[] a) {
        LoadingCache<Integer, String> c = com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(10).executor(Runnable::run).recordStats().build(i -> "v" + i);
        for (int i = 0; i < 100; i++) { c.get(i); }
        c.cleanUp(); System.out.println(c.estimatedSize() + " " + c.stats().loadCount() + " " + c.get(5));
        long[] now = {0}; Cache<String, Integer> t = com.github.benmanes.caffeine.cache.Caffeine.newBuilder().expireAfterWrite(java.time.Duration.ofSeconds(5)).ticker(() -> now[0]).executor(Runnable::run).build();
        t.put("a", 1); now[0] = 4_000_000_000L; System.out.print(t.getIfPresent("a")); now[0] = 6_000_000_000L; System.out.println(" " + t.getIfPresent("a"));
    }
}
