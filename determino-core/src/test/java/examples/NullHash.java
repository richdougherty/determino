package examples;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** {@code o.hashCode()} on null throws, and {@code Objects.hashCode(null)} is 0 (the JSR-166 TCK's testGet_NullPointerException). */
public class NullHash {
    public static void main(String[] args) {
        Object none = args.length > 5 ? args : null;
        StringBuilder seen = new StringBuilder("Objects.hashCode=" + Objects.hashCode(none));
        try {
            int h = none.hashCode();
            seen.append(" hashCode=").append(h);
        } catch (NullPointerException expected) {
            seen.append(" hashCode threw");
        }
        try {
            String v = new ConcurrentHashMap<String, String>().get(null);
            seen.append(" get=").append(v);
        } catch (NullPointerException expected) {
            seen.append(" get threw");
        }
        System.out.println(seen);
    }
}
