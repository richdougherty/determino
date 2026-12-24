package examples.jdk;
import java.util.concurrent.atomic.*;
public class AtomicUpdaters {
    static class Box { volatile int n; volatile Object ref; } static final Box BOX = new Box();
    public static void main(String[] a) throws Exception {
        AtomicStampedReference<Integer> asr = new AtomicStampedReference<>(1, 0); LongAdder adder = new LongAdder(); LongAccumulator acc = new LongAccumulator(Math::max, 0);
        AtomicMarkableReference<String> amr = new AtomicMarkableReference<>("a", false); AtomicIntegerFieldUpdater<Box> up = AtomicIntegerFieldUpdater.newUpdater(Box.class, "n"); AtomicReferenceFieldUpdater<Box, Object> rup = AtomicReferenceFieldUpdater.newUpdater(Box.class, Object.class, "ref");
        int n = 1000;
        Runnable r = () -> { for (int i = 0; i < n; i++) { adder.increment(); acc.accumulate(i % 7); up.incrementAndGet(BOX); } };
        Thread t1 = new Thread(r), t2 = new Thread(r); t1.start(); t2.start(); t1.join(); t2.join();
        int[] stamp = new int[1]; Integer ref = asr.get(stamp); boolean cas = asr.compareAndSet(ref, 2, stamp[0], stamp[0] + 1);
        boolean[] mark = new boolean[1]; amr.get(mark); amr.set("b", true);
        rup.set(BOX, "obj");
        System.out.println("adder=" + adder + " acc=" + acc + " up=" + BOX.n + " asr=" + asr.getStamp() + "/" + asr.getReference() + " cas=" + cas + " amr=" + amr.get(mark) + mark[0] + " ref=" + BOX.ref);
    }
}
