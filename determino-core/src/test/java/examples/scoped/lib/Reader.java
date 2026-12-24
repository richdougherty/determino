package examples.scoped.lib;

import examples.scoped.State;

/** A class with the same simple name, method and line numbers in both packages: their accesses are told apart by package. */
public final class Reader {
    private Reader() {}

    public static void read(State s) {
        s.r1 = s.y;
        s.r2 = s.x;
    }
}
