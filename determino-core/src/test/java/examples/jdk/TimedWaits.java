package examples.jdk;
import java.util.concurrent.*; import java.util.concurrent.locks.*;
public class TimedWaits {
    public static void main(String[] a) throws Exception {
        String what = a[0]; long t0 = System.nanoTime(); String r;
        if (what.equals("condition")) { ReentrantLock lock = new ReentrantLock(); Condition c = lock.newCondition(); lock.lock(); try { long left = c.awaitNanos(50_000_000L); r = "awaitNanos left=" + left; } finally { lock.unlock(); } }
        else if (what.equals("conditionAwait")) { ReentrantLock lock = new ReentrantLock(); Condition c = lock.newCondition(); lock.lock(); try { boolean ok = c.await(50, TimeUnit.MILLISECONDS); r = "await(50ms)=" + ok; } finally { lock.unlock(); } }
        else if (what.equals("tryLock")) { ReentrantLock lock = new ReentrantLock(); lock.lock(); boolean got = lock.tryLock(50, TimeUnit.MILLISECONDS); lock.unlock(); r = "tryLock(50ms)=" + got; }
        else if (what.equals("objectWait")) { Object o = new Object(); synchronized (o) { long t = System.nanoTime(); o.wait(50); } r = "Object.wait(50)"; }
        else if (what.equals("parkNanos")) { LockSupport.parkNanos(50_000_000L); r = "parkNanos(50ms)"; }
        else if (what.equals("semaphore")) { Semaphore s = new Semaphore(0); boolean got = s.tryAcquire(50, TimeUnit.MILLISECONDS); r = "tryAcquire(50ms)=" + got; }
        else if (what.equals("sqPoll")) { SynchronousQueue<Integer> q = new SynchronousQueue<>(); Integer v = q.poll(50, TimeUnit.MILLISECONDS); r = "poll(50ms)=" + v; }
        else { r = "unknown"; }
        System.out.println(r + " took=" + (System.nanoTime() - t0) / 1_000_000 + "ms");
    }
}
