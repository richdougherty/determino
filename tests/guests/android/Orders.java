/**
 * A thread stores, enters or leaves a monitor that it has already, and loads: whether the store can wait on x86 hangs on what
 * the monitor is by then. Its fields say which case it is. See `tests/art.rs`.
 */
public class Orders {
    static int x, thinEntered, thinLeft, hashedEntered, hashedLeft, waitedEntered, waitedLeft;

    public static void main(String[] args) throws Exception {
        Object thin = new Object(), hashed = new Object(), waited = new Object();
        System.identityHashCode(hashed);
        synchronized (waited) { waited.wait(1); }
        int all = 0;
        synchronized (thin) { x = 1; synchronized (thin) { all += thinEntered; } }
        synchronized (thin) { synchronized (thin) { x = 2; } all += thinLeft; }
        synchronized (hashed) { x = 3; synchronized (hashed) { all += hashedEntered; } }
        synchronized (hashed) { synchronized (hashed) { x = 4; } all += hashedLeft; }
        synchronized (waited) { x = 5; synchronized (waited) { all += waitedEntered; } }
        synchronized (waited) { synchronized (waited) { x = 6; } all += waitedLeft; }
        System.out.println(all + " " + x);
    }
}
