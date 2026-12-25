package probe.world;

import java.util.WeakHashMap;
import nz.rd.determino.guest.Search;

/** A WeakHashMap whose only key nothing else holds: its size after a collection that may or may not have come. */
public class WeakMap {
    public static Object run() {
        WeakHashMap<Object, String> map = new WeakHashMap<>();
        map.put(new Object(), "v");
        Search.from();
        int size = map.size();
        Search.until();
        return "size " + size;
    }
}
