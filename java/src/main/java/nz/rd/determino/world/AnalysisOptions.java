package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.List;

/**
 * What {@link World#analyze} records while it replays the history: at least one of these.
 *
 * <pre>{@code
 * Analysis analysis = world.analyze(new AnalysisOptions().races().accessLog("Till.balance"));
 * }</pre>
 */
public final class AnalysisOptions {
    private final List<String> words = new ArrayList<>();

    /** For {@link World#races} and {@link World#lostUpdates}, limited as in {@link World#detectRaces} if that was called on the world. */
    public AnalysisOptions races() {
        words.add("races");
        return this;
    }

    /** For {@link World#potentialRaces}, and all that {@link #races} records. */
    public AnalysisOptions potentialRaces() {
        words.add("potential races");
        return this;
    }

    /** For {@link World#staleLoads}. */
    public AnalysisOptions staleLoads() {
        words.add("stale loads");
        return this;
    }

    /** For {@link World#leakedFiles}. */
    public AnalysisOptions leakedFiles() {
        words.add("leaked files");
        return this;
    }

    /** For {@link World#unsyncedOutputs}. */
    public AnalysisOptions unsyncedOutputs() {
        words.add("unsynced outputs");
        return this;
    }

    /** For {@link World#missedNotifications}. */
    public AnalysisOptions missedNotifications() {
        words.add("missed notifications");
        return this;
    }

    /** For {@link World#lockOrderInversions}. */
    public AnalysisOptions lockOrderInversions() {
        words.add("lock order inversions");
        return this;
    }

    /** For {@link World#lastWriter} and {@link World#allocationSite}. */
    public AnalysisOptions origins() {
        words.add("origins");
        return this;
    }

    /** For {@link World#accessLog} of the same places. */
    public AnalysisOptions accessLog(String... places) {
        for (String place : places) {
            words.add("at " + place);
        }
        return this;
    }

    Object[] words() {
        if (words.isEmpty()) {
            throw new IllegalArgumentException("name what to analyze: races, potentialRaces, staleLoads, leakedFiles, lockOrderInversions, missedNotifications, unsyncedOutputs, origins or accessLog");
        }
        return words.toArray();
    }
}
