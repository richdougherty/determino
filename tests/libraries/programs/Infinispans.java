import org.infinispan.*; import org.infinispan.configuration.cache.*; import org.infinispan.configuration.global.*; import org.infinispan.manager.*; import java.util.concurrent.*;
public class Infinispans {
    public static void main(String[] a) throws Exception {
        try (EmbeddedCacheManager m = new DefaultCacheManager(new GlobalConfigurationBuilder().nonClusteredDefault().build())) {
            m.defineConfiguration("few", new ConfigurationBuilder().memory().maxCount(10).build()); m.defineConfiguration("short", new ConfigurationBuilder().expiration().lifespan(200, TimeUnit.MILLISECONDS).build());
            Cache<String, Integer> few = m.getCache("few"); for (int i = 0; i < 50; i++) few.put("k" + i, i); System.out.println(few.size() <= 10);
            Cache<String, Integer> s = m.getCache("short"); s.put("a", 1); System.out.println(s.get("a") + " " + s.putIfAbsent("a", 2) + " " + s.computeIfPresent("a", (k, v) -> v + 1)); Thread.sleep(400); System.out.println(s.get("a"));
            System.out.println(s.putAsync("b", 5).thenCompose(x -> s.getAsync("b")).get());
        } System.out.println("stopped");
    }
}
