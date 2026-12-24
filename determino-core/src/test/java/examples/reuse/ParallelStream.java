package examples.reuse;

import java.util.stream.IntStream;

/**
 * A parallel stream, run with java.util.concurrent UNDER_TEST: the first one initialises the stream's task class, whose
 * static initialiser (the JVM's, in a copy not stepped inside) asks the run's common pool for its parallelism.
 */
public class ParallelStream {
    public static void main(String[] args) {
        System.out.println(IntStream.range(0, 8).parallel().map(x -> x * 2).sum());
    }
}
