package examples.jdk;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.*; import java.util.concurrent.locks.*;
public class StampedAndRwLocks {
    static int x = 1; static long v = 10;
    public static void main(String[] a) throws Exception {
        ReentrantLock fair = new ReentrantLock(true); ReentrantReadWriteLock rw = new ReentrantReadWriteLock(); StampedLock sl = new StampedLock();
        AtomicInteger readers = new AtomicInteger(), maxReaders = new AtomicInteger(); AtomicInteger badValidate = new AtomicInteger();
        Runnable reader = () -> { for (int i = 0; i < 50; i++) { long stamp = sl.tryOptimisticRead(); long cur = v; if (!sl.validate(stamp)) { badValidate.incrementAndGet(); stamp = sl.readLock(); try { cur = v; } finally { sl.unlockRead(stamp); } } if (cur % 10 != 0 && cur != 42) badValidate.incrementAndGet(); } };
        Runnable writer = () -> { for (int i = 0; i < 50; i++) { long stamp = sl.writeLock(); try { v = 42; v = 10; } finally { sl.unlock(stamp); } } };
        Thread r1 = new Thread(reader), r2 = new Thread(reader), w = new Thread(writer); r1.start(); r2.start(); w.start(); r1.join(); r2.join(); w.join();
        Runnable rr = () -> { for (int i = 0; i < 50; i++) { rw.readLock().lock(); try { int n = readers.incrementAndGet(); maxReaders.accumulateAndGet(n, Math::max); } finally { readers.decrementAndGet(); rw.readLock().unlock(); } } };
        Thread a1 = new Thread(rr), a2 = new Thread(rr); a1.start(); a2.start(); a1.join(); a2.join();
        Condition c = fair.newCondition(); AtomicBoolean signalled = new AtomicBoolean();
        Thread waiter = new Thread(() -> { fair.lock(); try { c.await(100, TimeUnit.MILLISECONDS); signalled.set(true); } catch (Exception e) {} finally { fair.unlock(); } });
        waiter.start(); fair.lock(); try { c.signal(); } finally { fair.unlock(); } waiter.join();
        boolean heldByOther = fair.isLocked();
        System.out.println("badValidate=" + badValidate + " maxReaders=" + maxReaders + " signalled=" + signalled + " heldByOther=" + heldByOther + " x=" + x);
    }
}
