import org.eclipse.store.storage.embedded.types.*; import java.nio.file.*; import java.util.*;
public class EclipseStore {
    static class Root { List<String> names = new ArrayList<>(); Map<Integer, Root> kids = new HashMap<>(); }
    public static void main(String[] a) throws Exception {
        Path p = Path.of("store-dir"); Root r = new Root(); try (EmbeddedStorageManager m = EmbeddedStorage.start(r, p)) { r.names.add("a"); m.store(r.names); r.kids.put(3, new Root()); r.kids.get(3).names.add("b"); m.store(r.kids); }
        try (EmbeddedStorageManager m = EmbeddedStorage.start(p)) { Root x = (Root) m.root(); System.out.println(x.names + " " + x.kids.get(3).names); } try (var all = Files.walk(p)) { all.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); } System.out.println(Files.exists(p));
    }
}
