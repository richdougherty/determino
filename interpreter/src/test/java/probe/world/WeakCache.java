package probe.world;

import java.lang.ref.WeakReference;
import nz.rd.determino.guest.Search;

/** Check, then get: a weak reference that was not null a moment ago. A collection may come between (a world with "collect"). */
public class WeakCache {
    static WeakReference<Object> cached;

    public static Object run() {
        Object value = new Object();
        cached = new WeakReference<>(value);
        value = null;
        Search.from();
        String r;
        if (cached.get() != null) {
            r = cached.get() == null ? "null after the check" : "there";
        } else {
            r = "gone before the check";
        }
        Search.until();
        return r;
    }
}
