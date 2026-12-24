package examples.jdk;
import java.util.*; import java.util.concurrent.*; import java.util.stream.*;
public class ParallelStreams {
    public static void main(String[] a) throws Exception {
        long sum = IntStream.range(0, 10_000).parallel().sum();
        long seq = LongStream.range(0, 1000).sum();
        int[] arr = new Random(1).ints(5000).toArray(); Arrays.parallelSort(arr); boolean sorted = true; for (int i = 1; i < arr.length; i++) if (arr[i - 1] > arr[i]) sorted = false;
        List<Integer> top = IntStream.range(0, 100).parallel().boxed().collect(Collectors.toList());
        ForkJoinPool pool = new ForkJoinPool(2);
        int fjp = pool.invoke(new RecursiveTask<>() { protected Integer compute() { RecursiveTask<Integer> a = new RecursiveTask<>() { protected Integer compute() { return 1; } }; a.fork(); return 2 + a.join(); } }); pool.shutdown();
        int common = ForkJoinPool.commonPool().getParallelism();
        System.out.println("sum=" + sum + " seq=" + seq + " sorted=" + sorted + " top=" + top.size() + " fjp=" + fjp + " parallelism=" + common);
    }
}
