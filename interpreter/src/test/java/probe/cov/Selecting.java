package probe.cov;

import java.nio.channels.Selector;

/** A selector over channels. */
public class Selecting {
    public static Object run() throws Exception {
        try (Selector s = Selector.open()) {
            return s.selectNow();
        }
    }
}
