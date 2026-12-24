package examples.generated;

import java.util.function.IntSupplier;

/**
 * A racy counter whose bytes are defined again at run time (never loaded by name in the runs that use it): the
 * field and its unsynchronised increment belong to the class defined from these bytes, not to any class the
 * program loaded.
 */
public class Racer implements Runnable, IntSupplier {
    private int n;

    @Override
    public void run() {
        n++;
    }

    @Override
    public int getAsInt() {
        return n;
    }
}
