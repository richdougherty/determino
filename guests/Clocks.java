/** Reads both clocks before and after a wait: a park until a time of the wall clock's, or a sleep. */
public class Clocks {
    public static void main(String[] args) throws Exception {
        long nanos = System.nanoTime(), wall = System.currentTimeMillis();
        java.util.concurrent.locks.LockSupport.parkUntil(wall + 10);
        System.out.println("parked " + (System.nanoTime() - nanos) + " " + (System.currentTimeMillis() - wall));
        nanos = System.nanoTime();
        wall = System.currentTimeMillis();
        Thread.sleep(10);
        System.out.println("slept " + (System.nanoTime() - nanos) + " " + (System.currentTimeMillis() - wall));
    }
}
