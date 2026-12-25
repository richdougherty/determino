package examples.jdk;

import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveTask;
import java.util.stream.IntStream;

/** Work on a ForkJoinPool that is right in every run. */
public class PoolWork {
    private static final class Fib extends RecursiveTask<Integer> {
        private final int n;

        Fib(int n) {
            this.n = n;
        }

        @Override
        protected Integer compute() {
            if (n < 2) {
                return n;
            }
            Fib a = new Fib(n - 1);
            a.fork();
            return new Fib(n - 2).compute() + a.join();
        }
    }

    /** The numbers from one to another, less one: each half but the last given to the pool. */
    private static final class Sum extends RecursiveTask<Integer> {
        private final int from;
        private final int to;

        Sum(int from, int to) {
            this.from = from;
            this.to = to;
        }

        @Override
        protected Integer compute() {
            if (to - from == 1) {
                return from;
            }
            int middle = (from + to) / 2;
            Sum left = new Sum(from, middle);
            left.fork();
            return new Sum(middle, to).compute() + left.join();
        }
    }

    public static String sumOfFive() {
        return "" + ForkJoinPool.commonPool().invoke(new Sum(0, 5));
    }

    public static String parallelStream() {
        return "" + IntStream.range(0, 4).parallel().sum();
    }

    public static String parallelArray() {
        int[] a = new int[4];
        Arrays.parallelSetAll(a, i -> i);
        return Arrays.toString(a);
    }

    public static String forkAndJoin() {
        return "" + new Fib(3).invoke();
    }

    public static String ownPool() {
        return "" + new ForkJoinPool(2).invoke(new Fib(3));
    }
}
