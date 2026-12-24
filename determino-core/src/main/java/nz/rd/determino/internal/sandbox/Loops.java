package nz.rd.determino.internal.sandbox;

import java.util.Arrays;
import java.util.List;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.sandbox.Sites.Site;

/**
 * The heads of the program's loops, as the rewriter marks them, told to the engine's spin detection. Each loop site
 * becomes one {@link Engine.LoopSite} that carries how the scenario's loop rules treat it (a spin, working, or left
 * to the heuristic), and each back-edge reports to the thread's context accordingly. Nothing is reported from inside
 * a static initialiser the JVM runs.
 */
final class Loops {
    private final Machine machine;
    /** Found at the first loop. */
    private Table table;

    Loops(Machine machine) {
        this.machine = machine;
    }

    /**
     * A program's loop sites as some rules treat them, by site id: shared by its runs, as working one out takes several
     * strings. Each is made once, whichever run asks first, so that a run always sees the same one.
     */
    static final class Table {
        private final Sites sites;
        private final LoopRules rules;
        /** Grown by copying, and written only with the lock: one read here without it may be an old copy, that lacks some. */
        private volatile LoopSite[] made = new LoopSite[64];

        Table(Sites sites, LoopRules rules) {
            this.sites = sites;
            this.rules = rules;
        }

        LoopSite get(int siteId) {
            LoopSite[] all = made;
            LoopSite s = siteId < all.length ? all[siteId] : null;
            return s != null ? s : make(siteId);
        }

        private synchronized LoopSite make(int siteId) {
            LoopSite[] all = made;
            if (siteId >= all.length) {
                made = all = Arrays.copyOf(all, Math.max(siteId + 1, all.length * 2));
            }
            if (all[siteId] == null) {
                all[siteId] =
                        new LoopSite(sites.get(siteId), rules); // Its fields are final: safe to read without the lock.
            }
            return all[siteId];
        }
    }

    /**
     * A loop's site as the engine sees it: its {@code where} (as ops and the usual reports have it), how a rule names
     * it, and how the scenario's rules say to treat it. One per loop site, so the same object at every back-edge.
     */
    static final class LoopSite implements Engine.LoopSite {
        final String where, rule, line;
        final LoopRules.Treat treat;
        /** For a {@link LoopRules.Treat#TIE}: the rules that tie. */
        final List<String> tie;
        /** Whether a spin or working rule names it (not only the heuristic being off, or an aggressive rule). */
        final boolean ruled;

        LoopSite(Site site, LoopRules rules) {
            where = site.where();
            int colon = where.lastIndexOf(':');
            String method = where.substring(where.lastIndexOf('.', colon) + 1, colon);
            int at = Integer.parseInt(where.substring(colon + 1));
            // The rewriter names each loop "loop n", n from 0 in bytecode order: the rule counts from 1.
            int nth = site.name().startsWith("loop ")
                    ? Integer.parseInt(site.name().substring(5)) + 1
                    : -1;
            rule = site.owner() + "#" + method + (nth > 0 ? "[" + nth + "]" : ":" + at);
            line = site.owner() + "#" + method + ":" + at;
            treat = rules.treat(site.owner(), method, at, nth);
            tie = treat == LoopRules.Treat.TIE ? rules.naming(site.owner(), method, at, nth) : List.of();
            LoopRules.Treat named = rules.heuristic(true).treat(site.owner(), method, at, nth);
            ruled = named == LoopRules.Treat.SPIN || named == LoopRules.Treat.WORK;
        }

        @Override
        public String rule() {
            return rule;
        }

        @Override
        public String lineRule() {
            return line;
        }

        @Override
        public boolean ruled() {
            return ruled;
        }

        @Override
        public boolean aggressive() {
            return treat == LoopRules.Treat.AGGRESSIVE;
        }

        @Override
        public String toString() {
            return where;
        }
    }

    private LoopSite loopSite(int siteId) {
        if (table == null) {
            table = machine.program.sites.loops(machine.config.jvm().loopRules());
        }
        return table.get(siteId);
    }

    /** A loop's head. A loop that only looks at the same things again is waiting for them to change: {@link Ctx#loop}. */
    void loop(Ctx ctx, int siteId) {
        if (!machine.initialising(ctx)) {
            LoopSite s = loopSite(siteId);
            switch (s.treat) {
                case SPIN -> ctx.spin(s);
                case WORK -> ctx.work(s);
                case TIE -> tie(ctx, s);
                default -> ctx.loop(s);
            }
        }
    }

    /** A loop a spin rule and a working rule name as closely: the run ends, saying which. */
    private void tie(Ctx ctx, LoopSite s) {
        machine.unsupported(
                ctx,
                "the loop at " + s.where + " is named as closely by " + String.join(" and ", s.tie)
                        + ", a spin and a working loop: no rule decides; give one");
    }

    /** The head of a loop that is doing something of its own: never a spin, unless a rule says it is. */
    void work(Ctx ctx, int siteId) {
        if (!machine.initialising(ctx)) {
            LoopSite s = loopSite(siteId);
            if (s.treat == LoopRules.Treat.TIE) {
                tie(ctx, s);
            } else if (s.treat == LoopRules.Treat.SPIN) {
                ctx.spin(s);
            } else {
                ctx.work(s);
            }
        }
    }

    /** The head of a loop whose only state of its own is what it just gave {@link LoopsRt#carry}: see {@link Ctx#carried}. */
    void carried(Ctx ctx, int siteId) {
        if (machine.initialising(ctx)) {
            ctx.carried(null);
            return;
        }
        LoopSite s = loopSite(siteId);
        switch (s.treat) {
            case SPIN -> {
                ctx.carried(null); // What it carries doesn't count.
                ctx.spin(s);
            }
            case WORK -> {
                ctx.carried(null);
                ctx.work(s);
            }
            case AGGRESSIVE -> {
                ctx.carried(null); // What it carries doesn't count: only what another thread could see.
                ctx.loop(s);
            }
            case TIE -> {
                ctx.carried(null);
                tie(ctx, s);
            }
            default -> ctx.carried(s);
        }
    }

    /** The start of a count a loop keeps ({@link Ctx#counting}), unless the heuristic is off. */
    void counting(Ctx ctx) {
        if (machine.config.jvm().loopRules().heuristic() && !machine.initialising(ctx)) {
            ctx.counting();
        }
    }

    /** The end of a count the loop at {@code siteId} keeps (-1: in no loop of its method), unless the heuristic is off. */
    void counted(Ctx ctx, int siteId) {
        if (machine.config.jvm().loopRules().heuristic() && !machine.initialising(ctx)) {
            ctx.counted(siteId < 0 ? null : loopSite(siteId));
        }
    }
}
