package nz.rd.determino.interp;

/**
 * Which of the world's imperfections may happen in a run, each as a step of its own that the scheduler may take at any
 * point (see vm.Events). In a calm world none does, and a program meets them only where it asks (guest.Power,
 * guest.WallClock, System.gc).
 *
 * @param powerFailures how many times the power may fail in one run
 * @param collections whether the collector may run at any point
 * @param slow whether a timed wait may run out although other threads could still run
 * @param clockJumps how many times the wall clock may be set in one run
 * @param jumpMillis by how much, forward or back
 * @param heap the heap's size in bytes (0: no limit): see gc.Collector
 * @param failedWrites how many times the disk may refuse to write a file's content out (os.FileSystem.failNextWriteOut)
 * @param fullDisk whether the disk may run out of room at any point (os.FileSystem.fill)
 * @param wakes how many times in one run a thread in Object.wait or parked may go on for no reason, as the API allows
 */
public record World(int powerFailures, boolean collections, boolean slow, int clockJumps, long jumpMillis, long heap, int failedWrites, boolean fullDisk, int wakes) {
    public static final World CALM = new World(0, false, false, 0, 0, 0, 0, false);

    /** A world in which nobody wakes for no reason. */
    public World(int powerFailures, boolean collections, boolean slow, int clockJumps, long jumpMillis, long heap, int failedWrites, boolean fullDisk) {
        this(powerFailures, collections, slow, clockJumps, jumpMillis, heap, failedWrites, fullDisk, 0);
    }

    /** Whether anything but the program's own steps can happen. */
    public boolean eventful() {
        return powerFailures > 0 || collections || slow || clockJumps > 0 || failedWrites > 0 || fullDisk || wakes > 0;
    }

    /** From words with commas between: {@code crash}, {@code crash=2}, {@code collect}, {@code timeouts}, {@code clockjump}, {@code wakes}, {@code wakes=2}, {@code clockjump=2:5000} (how many, by how many milliseconds), {@code heap=4000000}, {@code failwrite}, {@code failwrite=2}, {@code fulldisk}. */
    public static World parse(String words) {
        int power = 0;
        boolean collect = false;
        boolean slow = false;
        int jumps = 0;
        long by = 3_600_000;
        long heap = 0;
        int failedWrites = 0;
        boolean fullDisk = false;
        int wakes = 0;
        for (String w : words == null || words.isBlank() ? new String[0] : words.split(",")) {
            String[] kv = w.trim().split("=");
            switch (kv[0]) {
                case "crash" -> power = kv.length > 1 ? Integer.parseInt(kv[1]) : 1;
                case "collect" -> collect = true;
                case "timeouts" -> slow = true;
                case "clockjump" -> {
                    String[] nBy = kv.length > 1 ? kv[1].split(":") : new String[] {"1"};
                    jumps = Integer.parseInt(nBy[0]);
                    by = nBy.length > 1 ? Long.parseLong(nBy[1]) : by;
                }
                case "heap" -> heap = Long.parseLong(kv[1]);
                case "failwrite" -> failedWrites = kv.length > 1 ? Integer.parseInt(kv[1]) : 1;
                case "fulldisk" -> fullDisk = true;
                case "wakes" -> wakes = kv.length > 1 ? Integer.parseInt(kv[1]) : 1;
                default -> throw new IllegalArgumentException("no such thing in a world: " + w + " (there is crash, collect, timeouts, clockjump, wakes, heap=bytes, failwrite, fulldisk)");
            }
        }
        return new World(power, collect, slow, jumps, by, heap, failedWrites, fullDisk, wakes);
    }
}
