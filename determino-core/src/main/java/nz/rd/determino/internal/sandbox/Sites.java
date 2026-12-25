package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The places in a program's bytecode that the rewriter turned into hooks: one record each, made once and shared by
 * every run of the program. A hook is passed its site's id; everything about the access that doesn't change from
 * run to run (which field, how it's declared, where in the source) is here, not in arguments or in state kept
 * between hook calls.
 */
public final class Sites {
    /**
     * @param owner the class that declares the field, by binary name (for a call site: the class called)
     * @param seenUnwritten whether another thread may have the object before this, a final field, is written
     *     ({@link ClassFacts#letsThisOut})
     * @param where {@code Class.method:line}, for people and scripts
     * @param code the class whose code the site is in, by binary name as a scope names it (a JDK class brought inside
     *     by its own name); null where it isn't known (an access through {@code Unsafe})
     * @param codeId {@link #code} as a small number ({@link Sites#codeId}), for tables by class; -1 for null
     */
    public record Site(
            int id,
            String owner,
            String name,
            boolean isStatic,
            boolean isVolatile,
            boolean isFinal,
            boolean seenUnwritten,
            String where,
            String code,
            int codeId) {
        /** What a location of this field is called, given its object's name (null for a static). */
        String location(String object) {
            return (object == null ? owner.substring(owner.lastIndexOf('.') + 1) : object) + "." + name;
        }
    }

    private final List<Site> sites = new ArrayList<>();
    private final Map<String, Integer> byKey = new HashMap<>();
    private final Map<String, Integer> codeIds = new HashMap<>();
    private final List<String> codes = new ArrayList<>();

    /**
     * By site id (ids are dense, from 0). Read on the run's hot path (every plain read asks), so read without a lock or
     * a boxed key: written under this object's lock, each write publishing the array again (a volatile write) so that a
     * reader that reads the field sees every element written before.
     */
    private volatile int[][] sources = new int[64][];

    /**
     * A class whose code holds sites, as a small number, the same for every run of the program: {@code code} by binary
     * or internal name, a JDK class brought inside by its copy's name or its own. -1 for null.
     */
    public synchronized int codeId(String code) {
        if (code == null) {
            return -1;
        }
        return codeIds.computeIfAbsent(Program.scoped(code), k -> {
            codes.add(k);
            return codes.size() - 1;
        });
    }

    /** The class {@link #codeId} numbered {@code id}, as a scope names it; null for -1. */
    public synchronized String code(int id) {
        return id < 0 ? null : codes.get(id);
    }

    private Site site(
            String owner,
            String name,
            boolean isStatic,
            boolean isVolatile,
            boolean isFinal,
            boolean seenUnwritten,
            String where,
            String code) {
        int codeId = codeId(code);
        return new Site(
                sites.size(), owner, name, isStatic, isVolatile, isFinal, seenUnwritten, where, code(codeId), codeId);
    }

    /**
     * @param ordinal which instruction of its method it is, so that two accesses on one line are two sites (-1: not an instruction)
     * @param code the class whose code makes the access ({@link Site#code}); two classes of one simple name are two sites
     */
    synchronized int field(
            String owner, String name, boolean isStatic, boolean isVolatile, String where, int ordinal, String code) {
        return field(owner, name, isStatic, isVolatile, false, false, where, ordinal, code);
    }

    synchronized int field(
            String owner,
            String name,
            boolean isStatic,
            boolean isVolatile,
            boolean isFinal,
            boolean seenUnwritten,
            String where,
            int ordinal,
            String code) {
        return byKey.computeIfAbsent("f " + owner + " " + name + " " + where + " " + ordinal + " " + code, k -> {
            add(site(owner, name, isStatic, isVolatile, isFinal, seenUnwritten, where, code));
            return sites.size() - 1;
        });
    }

    /** The owner given to a site whose class isn't known yet ({@link #linked}): by its name in the code of {@code by}. */
    static String unlinked(String owner, String by) {
        return UNLINKED + owner.replace('/', '.') + " in " + by;
    }

    private static final String UNLINKED = "?";

    /** For each site first given an owner by {@link #unlinked}: the site it is, by the owner's name. */
    private final Map<Integer, Map<String, Integer>> links = new HashMap<>();

    /**
     * The site that {@code id}, a field access whose class wasn't known as its code was rewritten, is with {@code owner}
     * as its class: {@code id} itself the first time (what depends on the load names it so), another for another owner.
     */
    synchronized int linked(int id, String owner, int modifiers) {
        return links.computeIfAbsent(id, k -> new HashMap<>()).computeIfAbsent(owner, k -> {
            Site s = sites.get(id);
            boolean first = s.owner().startsWith(UNLINKED);
            boolean isFinal = java.lang.reflect.Modifier.isFinal(modifiers);
            Site as = new Site(
                    first ? id : sites.size(),
                    owner,
                    s.name(),
                    s.isStatic(),
                    // A static final is set by its class's initialiser, by the JVM: as a volatile, never read stale.
                    java.lang.reflect.Modifier.isVolatile(modifiers) || isFinal && s.isStatic(),
                    isFinal && !s.isStatic(),
                    isFinal && !s.isStatic(),
                    s.where(),
                    s.code(),
                    s.codeId());
            if (first) {
                sites.set(id, as);
                keep(as);
            } else {
                add(as);
                sources(as.id(), sources(id));
                if (contained.contains(id)) {
                    contained.add(as.id());
                }
            }
            return as.id();
        });
    }

    /** Whether a site was given its owner as it ran, or is still to be. */
    synchronized boolean isLinked(int id) {
        return links.containsKey(id) || sites.get(id).owner().startsWith(UNLINKED);
    }

    /**
     * Of the sites on the same line on the same field (or on arrays' elements), {@code site}'s place in the code and how
     * many there are. A class's sites are numbered in the order of its code.
     */
    synchronized int[] placeAmongLike(Site site) {
        int before = 0, all = 0;
        for (Site s : sites) {
            if (s.name().equals(site.name())
                    && s.where().equals(site.where())
                    && s.owner().equals(site.owner())
                    && java.util.Objects.equals(s.code(), site.code())) {
                all++;
                before += s.id() < site.id() ? 1 : 0;
            }
        }
        return new int[] {before, all};
    }

    synchronized int call(String owner, String name, String where, String code) {
        return byKey.computeIfAbsent("c " + owner + " " + name + " " + where + " " + code, k -> {
            add(site(owner, name, true, false, false, false, where, code));
            return sites.size() - 1;
        });
    }

    /**
     * A call into instrumented code that hands its arguments' sources to the callee ({@link AddressDependencies}).
     *
     * @param callee the method called: name, descriptor, and whether it is static
     * @param arguments per argument ({@code this} first, for an instance method), the load sites it was produced by
     *     (empty: made here); null where they couldn't be traced or it isn't a reference
     */
    public record HandOver(String callee, int[][] arguments) {}

    /**
     * A method's reference parameter as a load site: a read through it is ordered after what the call handed over.
     *
     * @param method as {@link HandOver#callee}; {@code index} counts {@code this} and every parameter; {@code last}: the
     *     method's last parameter that is a site
     */
    public record Parameter(int site, String method, int index, boolean last) {}

    private final Map<Integer, HandOver> handOvers = new HashMap<>();
    private final Map<Integer, Parameter> parameters = new HashMap<>();

    /** @param ordinal as for {@link #field}: which instruction of its method the call is; {@code code} as there */
    synchronized int handOver(String where, int ordinal, String code, HandOver call) {
        return byKey.computeIfAbsent("h " + call.callee() + " " + where + " " + ordinal + " " + code, k -> {
            int id = sites.size();
            add(new Site(id, "call", call.callee(), true, false, false, false, where, null, -1));
            handOvers.put(id, call);
            return id;
        });
    }

    synchronized HandOver handOver(int id) {
        return handOvers.get(id);
    }

    synchronized int parameter(String owner, String method, int index, String where) {
        return byKey.computeIfAbsent("p " + owner + " " + method + " " + index, k -> {
            int id = sites.size();
            add(new Site(id, owner, "parameter " + index, false, false, false, false, where, null, -1));
            parameters.put(id, new Parameter(id, method, index, false));
            return id;
        });
    }

    /** Marks {@code id} as its method's last parameter site. */
    synchronized void lastParameter(int id) {
        Parameter p = parameters.get(id);
        parameters.put(id, new Parameter(id, p.method(), p.index(), true));
    }

    synchronized Parameter parameter(int id) {
        return parameters.get(id);
    }

    /**
     * For a read: the load sites that produce its receiver, as the rewriter traced them; null if it couldn't. For a
     * field store: the load sites its value was computed from (those that are {@linkplain #isContained contained}).
     */
    synchronized void sources(int id, int[] producedBy) {
        int[][] all = sources;
        if (id >= all.length) {
            all = Arrays.copyOf(all, Math.max(id + 1, all.length * 2));
        }
        all[id] = producedBy;
        sources = all;
    }

    int[] sources(int id) {
        int[][] all = sources;
        return id >= 0 && id < all.length ? all[id] : null;
    }

    /** By site id, as {@link #sources}: for an array element's load, the loads its index was computed from. */
    private volatile int[][] indexes = new int[64][];
    /** Whether the load at this site's id is one of some element's {@link #indexes}. */
    private volatile boolean[] makesIndex = new boolean[64];

    /** The load of an array's element at {@code id} has an index computed from what the loads {@code producedBy} returned. */
    synchronized void indexes(int id, int[] producedBy) {
        if (id >= 0) { // One without a site is after every load that gives an index: no need to know which.
            int[][] all = indexes;
            if (id >= all.length) {
                all = Arrays.copyOf(all, Math.max(id + 1, all.length * 2));
            }
            all[id] = producedBy;
            indexes = all;
        }
        boolean[] makes = makesIndex;
        for (int load : producedBy) {
            if (load < 0) {
                continue;
            }
            if (load >= makes.length) {
                makes = Arrays.copyOf(makes, Math.max(load + 1, makes.length * 2));
            }
            makes[load] = true;
        }
        makesIndex = makes;
    }

    /** What {@link #indexes(int, int[])} recorded; null for nothing. */
    int[] indexes(int id) {
        int[][] all = indexes;
        return id >= 0 && id < all.length ? all[id] : null;
    }

    boolean makesIndex(int id) {
        boolean[] all = makesIndex;
        return id >= 0 && id < all.length && all[id];
    }

    private final java.util.Set<Integer> contained = new java.util.HashSet<>();
    /** For each field ({@code owner.name}): the classes whose stores write constants to it, and those constants. */
    private final Map<String, Map<String, java.util.Set<Object>>> constants = new HashMap<>();

    /**
     * A field load whose value goes nowhere but into the values of field stores of its own method, each of which
     * lists it among its {@link #sources}: nothing else its thread does depends on what it returned
     * ({@link StoreSources}).
     */
    synchronized void contained(int loadSite) {
        contained.add(loadSite);
    }

    synchronized boolean isContained(int loadSite) {
        return contained.contains(loadSite);
    }

    /**
     * A store in class {@code storer} (by binary name) writes this constant to the field ({@code owner.name}): a
     * value a read of it may be promised, in a run that has loaded {@code storer}. Kept per class because the
     * classes are rewritten once for every run, as runs first load them, while which classes a run has loaded is
     * the run's own.
     */
    synchronized void constant(String storer, String field, Object value) {
        constants
                .computeIfAbsent(field, k -> new java.util.TreeMap<>())
                .computeIfAbsent(storer, k -> new java.util.TreeSet<>(java.util.Comparator.comparing(String::valueOf)))
                .add(value);
    }

    /**
     * The constants that stores in the classes {@code loaded} accepts write to a field ({@code owner.name}), in an
     * order that is the same in every run: what a read may be promised depends only on what its own run has loaded,
     * not on what earlier runs of the program did.
     */
    public synchronized List<Object> constants(String field, java.util.function.Predicate<String> loaded) {
        Map<String, java.util.Set<Object>> byStorer = constants.get(field);
        if (byStorer == null) {
            return List.of();
        }
        java.util.Set<Object> out = null;
        for (Map.Entry<String, java.util.Set<Object>> e : byStorer.entrySet()) {
            if (loaded.test(e.getKey())) {
                if (out == null) {
                    out = new java.util.TreeSet<>(java.util.Comparator.comparing(String::valueOf));
                }
                out.addAll(e.getValue());
            }
        }
        return out == null ? List.of() : List.copyOf(out);
    }

    /**
     * The sites as a snapshot the run's threads read without the lock: {@link #get} is on every field access, and a
     * monitor on each is two CASes. An element written into the snapshot after it was published may not be seen at
     * once: then, and for a site newer than the snapshot, the locked list.
     */
    private volatile Site[] snapshot = new Site[0];
    /** Per site, {@code owner.name}: the key the store buffer counts stores by, made once. */
    private volatile String[] keys = new String[0];
    /** Per site, its dependency path: the key and the load sites that produced its receiver, as {@link #path} names them. */
    private volatile String[] paths = new String[0];
    /** Per site, {@code "." + name}: what an object's name is followed by to name one of its fields. */
    private volatile String[] dotted = new String[0];
    /** Per site, the location of a static field of it: its class's simple name and the field's. */
    private volatile String[] statics = new String[0];

    private final Map<LoopRules, Loops.Table> loops = new java.util.concurrent.ConcurrentHashMap<>();

    /** The loop sites as {@code rules} treat them: the same table for every run with those rules. */
    Loops.Table loops(LoopRules rules) {
        return loops.computeIfAbsent(rules, r -> new Loops.Table(this, r));
    }

    private void add(Site site) {
        sites.add(site);
        String code = site.code();
        if (code != null
                && (code.startsWith("java.")
                        || code.startsWith("jdk.")
                        || code.startsWith("sun.")
                        || code.startsWith("com.sun.net."))) {
            jdks.add(site.where());
        }
        keep(site);
    }

    /** Each {@link Site#where} in the JDK's own code. */
    private final java.util.Set<String> jdks = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Whether a site known by {@code where}, as a step says it, is in the JDK's own code. */
    boolean inTheJdk(String where) {
        return jdks.contains(where);
    }

    private void keep(Site site) {
        int id = site.id();
        if (id >= snapshot.length) {
            int room = Math.max(16, snapshot.length * 2);
            snapshot = Arrays.copyOf(snapshot, room);
            keys = Arrays.copyOf(keys, room);
            paths = Arrays.copyOf(paths, room);
            dotted = Arrays.copyOf(dotted, room);
            statics = Arrays.copyOf(statics, room);
        }
        keys[id] = site.owner() + "." + site.name();
        paths[id] = null;
        dotted[id] = "." + site.name();
        statics[id] = (site.owner().substring(site.owner().lastIndexOf('.') + 1)) + "." + site.name();
        snapshot[id] = site;
    }

    Site get(int id) {
        Site[] s = snapshot;
        if (id < s.length) {
            Site site = s[id];
            if (site != null) {
                return site;
            }
        }
        return locked(id);
    }

    private synchronized Site locked(int id) {
        return sites.get(id);
    }

    /*
     * key and location read the per-site arrays without the lock. A site's slots are written in add, under the lock,
     * while its class is rewritten and before that class is defined; the program's code reaches the site only by
     * running the class, after the class is published (defining and initialising a class synchronizes), so the
     * writes happen-before these reads. A slot read as null or beyond the array would mean that chain was broken:
     * then the string is made from the site, equal to the one the slot holds.
     */

    /** {@code owner.name} of the site: the same string for the same site every time (an equal one at worst). */
    String key(Site site) {
        String[] k = keys;
        int id = site.id();
        String key = id < k.length ? k[id] : null;
        return key != null ? key : site.owner() + "." + site.name();
    }

    /**
     * How a read's path is named for the compiler layer: the location and the load sites that produced its
     * receiver ({@code sources}). For a field read at {@code loadSite} whose {@code sources} are the site's own
     * array, the string is made once; for anything else (an array element, a call, another array) it is made as asked.
     */
    String path(int loadSite, String field, int[] sources) {
        if (loadSite >= 0 && sources != null && sources == sources(loadSite) && loadSite < paths.length) {
            String cached = paths[loadSite];
            if (cached == null) {
                cached = paths[loadSite] = field + "#" + Arrays.toString(sources);
            }
            return cached;
        }
        return sources == null ? field : field + "#" + Arrays.toString(sources); // No other key is the field alone.
    }

    /**
     * What a location of the site's field is called, given its object's name (null for a static): the same string
     * {@link Site#location} gives, without building it again for a static.
     */
    String location(Site site, String object) {
        int id = site.id();
        String[] them = object == null ? statics : dotted;
        String known = id < them.length ? them[id] : null;
        if (known == null) { // See key: not expected.
            known = object == null
                    ? site.owner().substring(site.owner().lastIndexOf('.') + 1) + "." + site.name()
                    : "." + site.name();
        }
        return object == null ? known : object.concat(known);
    }

    public synchronized int size() {
        return sites.size();
    }
}
