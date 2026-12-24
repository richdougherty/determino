package nz.rd.determino.run;

import java.time.Duration;

/** How a search is going, for {@link Search#onProgress}. */
public record Progress(int runs, int pruned, int outcomes, Duration elapsed) {
    @Override
    public String toString() {
        long seconds = Math.max(1, elapsed.toSeconds());
        return runs + " runs, " + outcomes + " outcomes, " + seconds + " s (" + runs / seconds + " runs a second)";
    }
}
