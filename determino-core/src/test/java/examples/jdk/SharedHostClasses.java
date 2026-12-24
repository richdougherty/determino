package examples.jdk;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.time.zone.ZoneRulesProvider;

/**
 * Host classes every run shares (STATELESS) with static state that may change: refused where the table hasn't
 * reviewed it, used as they are where it has.
 */
public final class SharedHostClasses {
    private SharedHostClasses() {}

    /** ZoneRulesProvider keeps the providers registered with it, a program's own too: refused. */
    public static String zoneRulesProviders() {
        return "UTC: " + ZoneRulesProvider.getAvailableZoneIds().contains("UTC");
    }

    /** ZoneOffset caches its offsets, which within a run are one object for one offset, cached or not: audited. */
    public static String zoneOffsets() {
        return "same: " + (ZoneOffset.ofTotalSeconds(3600) == ZoneOffset.ofHours(1));
    }

    /**
     * ThreadLocal hashes each one from a counter, and on JDK 25 keeps a key of its own for its stack-trace print: both
     * audited.
     */
    public static String threadLocals() {
        ThreadLocal<String> t = ThreadLocal.withInitial(() -> "initial");
        String before = t.get();
        t.set("set");
        return before + " then " + t.get();
    }

    /** Collections.shuffle without a Random of the program's: with java.util outside, the host's {@code Collections.r}. */
    public static String shuffled() {
        List<Integer> l = new ArrayList<>(List.of(1, 2, 3));
        Collections.shuffle(l);
        return "size=" + l.size();
    }
}
