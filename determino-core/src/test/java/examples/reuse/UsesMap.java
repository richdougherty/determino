package examples.reuse;

import java.util.concurrent.ConcurrentHashMap;

/** Puts one entry in a {@link ConcurrentHashMap}, and prints its size. */
public class UsesMap {
    public static void main(String[] args) {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        map.put("a", "b");
        System.out.println(map.size());
    }
}
