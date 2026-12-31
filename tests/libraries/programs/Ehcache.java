import org.ehcache.*;
import org.ehcache.config.builders.*;
import org.ehcache.config.units.*;
import java.nio.file.*;

/** Three levels: heap, memory outside it, and the disk; the disk's is there again afterwards. */
public class Ehcache {
    static PersistentCacheManager manager(Path d) {
        return CacheManagerBuilder.newCacheManagerBuilder().with(CacheManagerBuilder.persistence(d.toFile()))
                .withCache("c", CacheConfigurationBuilder.newCacheConfigurationBuilder(Long.class, String.class,
                        ResourcePoolsBuilder.newResourcePoolsBuilder().heap(5, EntryUnit.ENTRIES).offheap(1, MemoryUnit.MB).disk(4, MemoryUnit.MB, true))).build(true);
    }

    public static void main(String[] a) throws Exception {
        Path d = Files.createTempDirectory("ehcache");
        try (var m = manager(d)) {
            Cache<Long, String> c = m.getCache("c", Long.class, String.class);
            for (long i = 0; i < 50; i++) c.put(i, "v" + i);
            System.out.println(c.get(0L) + c.get(49L) + c.get(50L) + c.putIfAbsent(1L, "x") + c.replace(2L, "v2", "y"));
        }
        try (var m = manager(d)) {
            Cache<Long, String> c = m.getCache("c", Long.class, String.class);
            System.out.println(c.get(0L) + c.get(49L) + c.get(2L));
        }
        System.exit(0);
    }
}
