package probe.world;

import nz.rd.determino.guest.Search;

/** How long something took, by each clock. Somebody may set the wall clock meanwhile (a world with "clockjump"). */
public class Elapsed {
    public static Object run() {
        Search.from();
        long wall = System.currentTimeMillis();
        long nano = System.nanoTime();
        long wallTook = System.currentTimeMillis() - wall;
        long nanoTook = System.nanoTime() - nano;
        Search.until();
        return "by the wall clock " + (wallTook < 0 ? "less than nothing" : wallTook > 1000 ? "an age" : "a moment")
            + ", by nanoTime " + (nanoTook < 0 ? "less than nothing" : nanoTook > 1_000_000_000L ? "an age" : "a moment");
    }
}
