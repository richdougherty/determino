package examples.nodes;

import nz.rd.determino.Guest;

/** Nodes that each say their name once. */
public class Racers {
    public static void greet(String name) {
        Guest.send("harness", name);
    }
}
