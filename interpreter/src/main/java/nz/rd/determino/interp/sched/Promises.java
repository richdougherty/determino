package nz.rd.determino.interp.sched;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which promises a search tries. A memory with promises lets a thread promise any store at all, and counts only the
 * runs in which every promise is kept. Trying "any store at all" is neither possible nor needed: a promise can only be
 * kept by a store the thread really makes, so the stores to offer are those the thread was seen to make. A search
 * starts with none; each run tells of the stores its threads made; a store not seen before makes the search go round
 * again with it on offer, as with a place found loud. The search's answer counts once a whole pass saw no new store.
 *
 * <p>Why that loses nothing: take a run of the model with promises, and its first promise that this search never
 * offered. Up to that promise the run is one the search makes. The thread keeps the promise later, and by the model's
 * own rule (corpus/promising P24) could do so running alone from where it promised; that lone run needs no further
 * promise of other threads, so the search makes it too, and sees the store.
 *
 * <p>A store is named so that the name is the same in every run: the thread by its stable number, the place by its
 * holder's name, a number or null by itself, an object by its name.
 */
public class Promises {
    /** A reference value, by the object's name. */
    public record Named(long id) {}

    public record Store(long thread, long holder, int index, Object value) {}

    /** No promises: a single run, or a memory without them. */
    public static final Promises NONE = new Promises() {
        @Override
        public void made(Store s) {}
    };

    private final Set<Store> seen = new LinkedHashSet<>();
    private boolean foundNew;

    /** A run saw this store made as a new write to a loud place. */
    public void made(Store s) {
        foundNew |= seen.add(s);
    }

    static Promises of(List<Store> stores) {
        Promises p = new Promises();
        p.seen.addAll(stores);
        return p.fixed();
    }

    /** These stores on offer, and none that comes to be seen later. */
    public Promises fixed() {
        Promises p = new Promises() {
            @Override
            public void made(Store s) {}
        };
        p.seen.addAll(seen);
        return p;
    }

    public List<Store> offered() {
        return new ArrayList<>(seen);
    }

    public boolean foundNewAndReset() {
        boolean f = foundNew;
        foundNew = false;
        return f;
    }
}
