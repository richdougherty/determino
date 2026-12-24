package nz.rd.determino.internal.engine;

import java.util.*;
import nz.rd.determino.internal.engine.toy.Toy;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/**
 * Toy programs as text, for a counterexample that is easier to read as one line than as a body:
 * {@code "tso|sc ; name: insn, insn ; name: ..."}, threads in age order. {@code w x n} store, {@code r x} read,
 * {@code aw x n} wait for memory to hold n, {@code l/ul L} lock and unlock, {@code f} fence, {@code sp x n} spin with
 * a hint, {@code lp x n} without, {@code t} read the time, {@code e} emit, {@code loc} a local step, {@code throw};
 * a thread whose name starts with {@code d} is a daemon. Written to look for programs that break
 * {@link Reduction#NEEDED_DEPARTURES}; {@code main} runs one program, or a random campaign over an
 * alphabet ({@code rand n threads length tso|sc "insn;insn;..."}).
 */
public final class ToyText {
    static Body program(String text, boolean[] opts) {
        String[] parts = text.split(";");
        boolean tso = parts[0].trim().equals("tso");
        List<String> names = new ArrayList<>();
        List<String[]> codes = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            String[] nc = parts[i].split(":");
            names.add(nc[0].trim());
            codes.add(nc.length < 2 || nc[1].trim().isEmpty() ? new String[0] : nc[1].trim().split("\\s*,\\s*"));
        }
        return main -> {
            Toy.Memory m = tso ? Toy.tso() : Toy.sc();
            Map<String, Toy.Var> vars = new TreeMap<>();
            Map<String, Toy.Mutex> locks = new HashMap<>();
            StringBuilder[] regs = new StringBuilder[names.size()];
            List<Ctx> ts = new ArrayList<>();
            for (String[] code : codes) for (String in : code) { String[] a = in.split("\\s+");
                if (List.of("r","w","aw","sp","lp","inc").contains(a[0])) vars.computeIfAbsent(a[1], Toy.Var::new);
                if (List.of("l","ul","ful","tl","tryl").contains(a[0])) locks.computeIfAbsent(a[1], Toy.Mutex::new); }
            for (int t = 0; t < names.size(); t++) {
                int me = t;
                regs[me] = new StringBuilder();
                boolean daemon = names.get(t).startsWith("d");
                ts.add(main.spawn(names.get(t), c -> {
                    int last = 0;
                    int k = 0;
                    for (String in : codes.get(me)) {
                        k++;
                        String[] a = in.split("\\s+");
                        switch (a[0]) {
                            case "r" -> { last = m.read(c, vars.get(a[1]), null); regs[me].append(last); }
                            case "w" -> m.write(c, vars.get(a[1]), Integer.parseInt(a[2]), null);
                            case "inc" -> m.write(c, vars.get(a[1]), last + 1, null);
                            case "aw" -> { Toy.Var x = vars.get(a[1]); int want = Integer.parseInt(a[2]);
                                c.await(Op.use("await", x.toString()), () -> x.value == want, Engine.NEVER); }
                            case "f" -> m.fence(c);
                            case "l" -> locks.get(a[1]).lock(c);
                            case "ul" -> locks.get(a[1]).unlock(c, null);
                            case "ful" -> { m.fence(c); locks.get(a[1]).unlock(c, null); }
                            case "tryl" -> regs[me].append(locks.get(a[1]).tryLock(c) ? "T" : "F");
                            case "tl" -> regs[me].append(locks.get(a[1]).tryLock(c, Long.parseLong(a[2]) * 1000L) ? "T" : "F");
                            case "loc" -> c.step(Op.local("local"));
                            case "sl" -> Toy.sleep(c, Long.parseLong(a[1]) * 1000L);
                            case "t" -> { c.step(Op.use("read the time", Op.TIME)); regs[me].append("@" + c.now() / 1000); }
                            case "sp" -> { int n = a.length > 3 ? Integer.parseInt(a[3]) : 3; int want = Integer.parseInt(a[2]);
                                for (int i = 0; i < n && (last = m.read(c, vars.get(a[1]), null)) != want; i++) c.pause(Op.local("spin"));
                                regs[me].append(last); }
                            case "lp" -> { int n = a.length > 3 ? Integer.parseInt(a[3]) : 4; int want = Integer.parseInt(a[2]); String site = "t" + me + "." + k;
                                for (int i = 0; i < n && (last = m.read(c, vars.get(a[1]), null)) != want; i++) c.loop(site);
                                regs[me].append(last); }
                            case "ch" -> regs[me].append(Toy.fails(c, "ch", 0.1) ? "X" : "O");
                            case "ch3" -> regs[me].append(c.choose("ch3", List.of("a", "b", "c"), 0.1));
                            case "throw" -> throw new RuntimeException("boom");
                            case "e" -> c.emit(names.get(me) + k);
                            default -> throw new IllegalArgumentException(in);
                        }
                    }
                }, daemon));
            }
            for (int t = 0; t < ts.size(); t++) if (!names.get(t).startsWith("d")) Toy.join(main, ts.get(t));
            StringBuilder sb = new StringBuilder();
            for (Toy.Var x : vars.values()) sb.append(x).append('=').append(x.value).append(' ');
            sb.append('|');
            for (int t = 0; t < regs.length; t++) sb.append(' ').append(names.get(t)).append(':').append(regs[t]);
            if (opts[1]) sb.append(" @").append(main.now() / 1000);
            main.emit(sb.toString());
        };
    }

    /** Plain search against needed departures at {@code bound}: empty if the outcomes are the same, else what differs. */
    static String compare(String text, int bound, boolean busy, boolean time, int cap, boolean verbose) {
        Body p = program(text, new boolean[] {busy, time});
        java.util.function.UnaryOperator<Config> cfg = c -> c.busyTime(busy).stepLimit(3000).timeLimit(50_000_000L);
        SearchResult plain = Explorer.of(p).bound(bound).reduction(Reduction.NONE).maxRuns(cap).configure(cfg).run();
        if (!plain.complete()) return "TOOBIG";
        SearchResult red = Explorer.of(p).bound(bound).reduction(Reduction.NEEDED_DEPARTURES).configure(cfg).run();
        TreeSet<String> missing = new TreeSet<>(plain.outcomes().keySet());
        missing.removeAll(red.outcomes().keySet());
        TreeSet<String> extra = new TreeSet<>(red.outcomes().keySet());
        extra.removeAll(plain.outcomes().keySet());
        StringBuilder sb = new StringBuilder();
        if (verbose) { sb.append("bound " + bound + ": plain " + plain.runs() + " runs, " + plain.outcomes().size() + " outcomes; reduced " + red.runs() + " runs, " + red.outcomes().size() + " outcomes\n");
            for (String o : plain.outcomes().keySet()) sb.append("   " + (red.outcomes().containsKey(o) ? "  " : "- ") + o + "\n"); }
        for (String o : missing) sb.append("  LOST [" + o + "] by " + plain.schedules().get(o).departures() + "\n");
        for (String o : extra) sb.append("  EXTRA [" + o + "] by " + red.schedules().get(o) + "\n");
        return missing.isEmpty() && extra.isEmpty() && !verbose ? "" : sb.toString();
    }

    public static void main(String[] args) throws Exception {
        boolean busy = Boolean.getBoolean("busy"), time = Boolean.getBoolean("time");
        int maxBound = Integer.getInteger("bound", 3), minBound = Integer.getInteger("minBound", 1);
        if (args[0].equals("red")) {
            // red <program> <outcome substring>: the reduced search only, at -Dbound
            Body p = program(args[1], new boolean[] {busy, time});
            SearchResult red = Explorer.of(p).bound(maxBound).reduction(Reduction.NEEDED_DEPARTURES).configure(c -> c.busyTime(busy).stepLimit(3000).timeLimit(50_000_000L)).run();
            System.out.println("reduced bound " + maxBound + ": " + red.runs() + " runs");
            for (var e : red.schedules().entrySet()) if (e.getKey().contains(args[2])) System.out.println("  FOUND [" + e.getKey() + "] by " + e.getValue().departures() + "\n   races " + red.races().get(e.getKey()));
            return;
        }
        if (args[0].equals("rand")) {
            // rand <n> <threads> <len> <tso|sc> <insn;insn;...> [seed0]
            int n = Integer.parseInt(args[1]), threads = Integer.parseInt(args[2]), len = Integer.parseInt(args[3]);
            String[] alpha = args[5].split("\\s*;\\s*");
            long seed0 = args.length > 6 ? Long.parseLong(args[6]) : 0;
            int cap = Integer.getInteger("cap", 40000);
            var pool = java.util.concurrent.Executors.newFixedThreadPool(Integer.getInteger("par", 3));
            List<java.util.concurrent.Future<String>> fs = new ArrayList<>();
            for (int s = 0; s < n; s++) {
                SplittableRandom r = new SplittableRandom(seed0 + s);
                StringBuilder sb = new StringBuilder(args[4]);
                for (int t = 0; t < threads; t++) {
                    sb.append("; t" + t + ": ");
                    int l = Boolean.getBoolean("varlen") ? 1 + r.nextInt(len) : len;
                    for (int i = 0; i < l; i++) sb.append(i == 0 ? "" : ", ").append(alpha[r.nextInt(alpha.length)]);
                    if (Boolean.getBoolean("fence")) sb.append(", f");
                }
                String text = sb.toString();
                fs.add(pool.submit(() -> { StringBuilder out = new StringBuilder();
                    for (int b = minBound; b <= maxBound; b++) { String res = compare(text, b, busy, time, cap, false);
                        if (res.equals("TOOBIG")) { out.append("TOOBIG\n"); break; }
                        if (!res.isEmpty()) { out.append("PROGRAM " + text + "\n bound " + b + "\n" + res); break; } }
                    return out.toString(); }));
            }
            int big = 0, lost = 0;
            for (var f : fs) { String o = f.get(); if (o.startsWith("TOOBIG")) big++; else if (!o.isEmpty()) { lost++; if (lost <= 6) System.out.print(o); } }
            System.out.println("programs " + n + " toobig " + big + " differing " + lost);
            pool.shutdown();
            return;
        }
        for (int b = minBound; b <= maxBound; b++) System.out.print(compare(args[0], b, busy, time, Integer.MAX_VALUE, true));
    }
}
