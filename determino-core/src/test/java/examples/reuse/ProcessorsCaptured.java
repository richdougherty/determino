package examples.reuse;

import java.util.Spliterator;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.stream.StreamSupport;

/**
 * What the processor count sizes in a parallel stream, run with java.util.concurrent UNDER_TEST: how many times the stream
 * splits a source of 64 elements. The stream's task class sizes its leaves from {@code LEAF_TARGET}, which its static
 * initialiser (the JVM's, in a copy not stepped inside) sets from the common pool's parallelism, once per loader.
 */
public final class ProcessorsCaptured {
    private ProcessorsCaptured() {}

    private static final class Range implements Spliterator.OfInt {
        private final AtomicInteger splits;
        private int from;
        private final int to;

        Range(int from, int to, AtomicInteger splits) {
            this.from = from;
            this.to = to;
            this.splits = splits;
        }

        @Override
        public OfInt trySplit() {
            int mid = (from + to) >>> 1;
            if (mid <= from) {
                return null;
            }
            splits.incrementAndGet();
            Range lo = new Range(from, mid, splits);
            from = mid;
            return lo;
        }

        @Override
        public boolean tryAdvance(IntConsumer action) {
            if (from >= to) {
                return false;
            }
            action.accept(from++);
            return true;
        }

        @Override
        public long estimateSize() {
            return to - from;
        }

        @Override
        public int characteristics() {
            return SIZED | SUBSIZED | ORDERED | IMMUTABLE;
        }
    }

    public static String splits() {
        AtomicInteger splits = new AtomicInteger();
        int sum = StreamSupport.intStream(new Range(0, 64, splits), true).sum();
        return "processors=" + Runtime.getRuntime().availableProcessors()
                + " parallelism=" + ForkJoinPool.getCommonPoolParallelism()
                + " splits=" + splits.get() + " sum=" + sum;
    }
}
