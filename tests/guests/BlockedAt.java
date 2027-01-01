/** Where a thread stands that waits for a monitor: in HotSpot's interpreter after the instruction, elsewhere at it. */
public class BlockedAt {
    static final Object LOCK = new Object();
    static int n;
    static void takes() {
        n++;
        synchronized (LOCK) {
            n++;
        }
    }
    static synchronized void whole() {
        n++;
    }
    public static void main(String[] a) throws Exception {
        for (Runnable r : new Runnable[] {BlockedAt::takes, BlockedAt::whole, BlockedAt::takes}) {
            Thread t = new Thread(r);
            synchronized (LOCK) { synchronized (BlockedAt.class) {
                t.start();
                while (t.getState() != Thread.State.BLOCKED) Thread.sleep(1);
                System.out.println(t.getStackTrace()[0]);
            } }
            t.join();
        }
    }
}
