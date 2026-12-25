package nz.rd.determino.interp;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.classes.ClassSource;

/**
 * {@code Table <classes dirs> <runs> <class,class,…> <platform;platform;…>}: searches each program on each platform
 * and prints the outcomes found as a table. A platform is {@code sequential} or {@code VM/TIER/ARCH[/OS]}. A cell says
 * "every schedule" only where the search ended by itself; otherwise the outcomes are those found within the runs given.
 */
public final class Table {
    public static void main(String[] args) {
        Path[] dirs = java.util.Arrays.stream(args[0].split(java.io.File.pathSeparator)).map(Path::of).toArray(Path[]::new);
        int bound = Integer.parseInt(args[1]);
        List<Platform> platforms = new ArrayList<>();
        for (String s : args[3].split(";")) {
            String[] p = s.split("/");
            platforms.add(s.equals("sequential") ? Platform.sequential() : new Platform(Platform.Arch.valueOf(p[2]), Platform.Vm.valueOf(p[0]), Platform.Tier.valueOf(p[1]), 21, p.length > 3 ? Platform.Os.valueOf(p[3]) : Platform.Os.LINUX));
        }
        System.out.println("| program | platform | outcomes | runs | ms |");
        System.out.println("|---|---|---|---|---|");
        for (String program : args[2].split(",")) {
            for (Platform p : platforms) {
                long t0 = System.nanoTime();
                String cell;
                String runs;
                try {
                    Referee.Search s = new Referee(p, new ClassSource(dirs)).search(program, bound);
                    cell = String.join(" ", s.outcomes().keySet().stream().sorted().toList());
                    runs = s.runs() + (s.notModelled() != null ? " (not modelled in some runs: " + s.notModelled() + ")"
                        : !s.exhaustive() ? " (bound reached)" : s.leftOut().isEmpty() ? " (every schedule)" : " (every schedule not left out)");
                } catch (Unmodelled e) {
                    cell = "not modelled: " + e.getMessage();
                    runs = "";
                }
                System.out.println("| " + program + " | " + p + " | " + cell + " | " + runs + " | " + (System.nanoTime() - t0) / 1_000_000 + " |");
            }
        }
    }
}
