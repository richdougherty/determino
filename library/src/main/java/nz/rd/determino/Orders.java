package nz.rd.determino;

import java.util.function.Supplier;
import nz.rd.determino.interp.sched.DepthFirst;
import nz.rd.determino.interp.sched.Order;
import nz.rd.determino.interp.sched.RandomWalk;

/** The searches there are, for {@link Setup#by}. Another one is a class that implements {@link Order}. */
public final class Orders {
    private Orders() {}

    /** Everything there is, the last choices first: what is used where nothing else is said. */
    public static Supplier<Order> depthFirst() {
        return DepthFirst::new;
    }

    /** A coin at each choice. It sees something of everywhere early, and never knows that it has seen everything. */
    public static Supplier<Order> randomWalk(long seed) {
        return () -> new RandomWalk(seed);
    }
}
