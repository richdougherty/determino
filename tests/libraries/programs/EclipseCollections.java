import java.util.concurrent.*;
import org.eclipse.collections.api.*;
import org.eclipse.collections.impl.factory.*;
import org.eclipse.collections.impl.factory.primitive.*;
import org.eclipse.collections.impl.parallel.ParallelIterate;

public class EclipseCollections {
    public static void main(String[] a) {
        var m = IntObjectMaps.mutable.<String>empty();
        for (int i = 0; i < 100; i++) m.put(i * 31, "v" + i);
        m.remove(31);
        System.out.println(m.size() + " " + m.get(62) + " " + m.get(31) + " " + m.keySet().sum());
        var l = Lists.mutable.of("a", "bb", "cc", "ddd");
        System.out.println(l.groupBy(String::length).get(2) + " " + l.partition(s -> s.length() > 1).getRejected() + " " + l.makeString("<", "|", ">"));
        var bag = Bags.mutable.of("x", "y", "x");
        System.out.println(bag.occurrencesOf("x") + " " + IntLists.mutable.of(3, 1, 2).sortThis());
        ExecutorService e = Executors.newFixedThreadPool(3);
        LongAdder n = new LongAdder();
        ParallelIterate.forEach(Interval(1000), i -> n.add(i), 100, e);
        System.out.println(n.sum());
        e.shutdown();
    }
    static org.eclipse.collections.impl.list.Interval Interval(int n) { return org.eclipse.collections.impl.list.Interval.oneTo(n); }
    static class LongAdder extends java.util.concurrent.atomic.LongAdder { }
}
