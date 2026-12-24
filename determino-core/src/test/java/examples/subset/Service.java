package examples.subset;

import examples.subset.cache.Cache;

/**
 * A service over a cache, with a lost update of its own: two requests at once can count one. Explored, a run finds
 * it; treated as THREAD_SAFE, each call is atomic and it never happens.
 */
public final class Service {
    private final Cache cache = new Cache();
    private int requests;

    public String handle(String k) {
        int r = requests;
        requests = r + 1;
        return cache.get(k, String::toUpperCase);
    }

    public String counts() {
        return "loads=" + cache.loads() + " requests=" + requests;
    }
}
