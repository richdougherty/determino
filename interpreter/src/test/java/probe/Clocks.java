package probe;

import nz.rd.determino.guest.WallClock;

/** A deadline kept on the wall clock and one kept on nanoTime, when the wall clock may be set an hour forward or back. */
public class Clocks {
    public static Object run() throws Exception {
        long wall0 = System.currentTimeMillis();
        long mono0 = System.nanoTime();
        long jump = WallClock.mayJump(3_600_000);
        Thread.sleep(50);
        long byWall = System.currentTimeMillis() - wall0;
        long byMono = (System.nanoTime() - mono0) / 1_000_000;
        return "wall set by " + jump + ": elapsed by wall clock " + byWall + " ms, by nanoTime " + byMono + " ms";
    }
}
