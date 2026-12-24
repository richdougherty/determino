package examples.scoped;

/** The fields the {@link Programs} share. */
public final class State {
    public int x;
    public int y;
    public volatile int v;
    public volatile int vx;
    public volatile int vy;
    public int r1 = -1;
    public int r2 = -1;
    public Node head;
    /** A static, which every load reads by the same path. */
    public static int sx;

    /** An object published through {@link #head}. */
    public static final class Node {
        public int value;
    }
}
