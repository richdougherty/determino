package probe;

/** Double-checked locking without volatile: a reader may see the object before the field its constructor set. "0" is that. */
public class DoubleChecked {
    static class Box {
        int v;

        Box() {
            v = 42;
        }
    }

    static Box box;

    static Box get() {
        Box b = box;
        if (b == null) {
            synchronized (DoubleChecked.class) {
                b = box;
                if (b == null) {
                    box = b = new Box();
                }
            }
        }
        return b;
    }

    public static Object run() throws InterruptedException {
        int[] got = new int[2];
        Thread a = new Thread(() -> got[0] = get().v);
        Thread b = new Thread(() -> got[1] = get().v);
        a.start();
        b.start();
        a.join();
        b.join();
        return got[0] + "," + got[1];
    }
}
