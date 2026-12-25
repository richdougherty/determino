package nz.rd.determino.interp;

import java.nio.file.Path;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.sched.Chooser;

/** {@code Main <classes dirs, separated as a class path> <class> [arch] [tier] [search N | seed S | find OUTCOME N]}: runs a program's {@code static Object run()}. */
public final class Main {
    public static void main(String[] args) {
        Platform p = args.length > 2 ? Platform.hotspot(Platform.Arch.valueOf(args[2]), args.length > 3 ? Platform.Tier.valueOf(args[3]) : Platform.Tier.C2) : Platform.sequential();
        p = p.on(Platform.Os.valueOf(System.getProperty("interp.os", "LINUX")));
        Referee referee = new Referee(p, new ClassSource(java.util.Arrays.stream(args[0].split(java.io.File.pathSeparator)).map(Path::of).toArray(Path[]::new)));
        if (args.length > 5 && args[4].equals("search")) {
            long t0 = System.nanoTime();
            Referee.Search s = referee.search(args[1], Integer.parseInt(args[5]));
            System.out.println(p + ": " + s + " loud places " + s.loudPlaces() + ", " + (System.nanoTime() - t0) / 1_000_000 + " ms");
            s.outcomes().forEach((o, script) -> System.out.println("  " + o + "  by " + java.util.Arrays.toString(script)));
            return;
        }
        if (args.length > 6 && args[4].equals("find")) {
            // Random runs, each from its seed, until one gives the outcome: found with its script, or not found within the number.
            int n = Integer.parseInt(args[6]);
            for (long seed = 1; seed <= n; seed++) {
                Referee.Run r = referee.random(args[1], seed);
                if (r.outcome().equals(args[5])) {
                    System.out.println(p + ": " + args[5] + " found, seed " + seed + ", script " + java.util.Arrays.toString(r.script()));
                    return;
                }
            }
            System.out.println(p + ": " + args[5] + " not found within " + n + " random runs");
            return;
        }
        Referee.Run r = args.length > 5 ? referee.random(args[1], Long.parseLong(args[5])) : referee.run(args[1], Chooser.FIRST);
        System.out.print(r.out());
        System.out.println(r.outcome());
        System.out.println(r.steps() + " steps; script " + java.util.Arrays.toString(r.script()));
        r.modelsMet().forEach((k, v) -> System.out.println("  " + v + "  " + k));
    }
}
