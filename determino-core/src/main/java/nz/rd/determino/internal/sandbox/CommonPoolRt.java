package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.TRUSTED;
import static nz.rd.determino.internal.sandbox.Rt.unsupported;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks for the common pool's users, the JDK's streams and {@code Arrays}' parallel methods: on the run's own common
 * pool, when java.util.concurrent is inside. With it outside, a parallel stream ends the run.
 */
public final class CommonPoolRt {
    private CommonPoolRt() {}

    private static final Class<?> HOST_PIPELINE = hostClass("java.util.stream.AbstractPipeline");
    private static final java.lang.invoke.VarHandle SOURCE_STAGE = pipelineField("sourceStage", HOST_PIPELINE);
    private static final java.lang.invoke.VarHandle SOURCE_CLOSE = pipelineField("sourceCloseAction", Runnable.class);

    private static Class<?> hostClass(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    private static java.lang.invoke.VarHandle pipelineField(String name, Class<?> type) {
        try {
            return TRUSTED == null || HOST_PIPELINE == null ? null : TRUSTED.findVarHandle(HOST_PIPELINE, name, type);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /**
     * After a call that returned a stream: if it is the JDK's own pipeline (a collection's {@code stream()},
     * {@code IntStream.range}, a random's {@code ints()}, a {@code parallel()} on one), the run's copy of the same
     * stream instead: its source's spliterator, parallel if it was, closing as it would. Its parallel work then runs on
     * the run's common pool. Anything else (the run's copy already, the program's own stream) as it is.
     */
    public static java.util.stream.BaseStream<?, ?> adoptStream(java.util.stream.BaseStream<?, ?> s) {
        if (s == null
                || s.getClass().getClassLoader() != null
                || HOST_PIPELINE == null
                || !HOST_PIPELINE.isInstance(s)) {
            return s;
        }
        Copies copies = copies();
        if (copies == null) {
            return s;
        }
        try {
            boolean parallel = s.isParallel();
            Runnable close = SOURCE_STAGE == null || SOURCE_CLOSE == null
                    ? null
                    : (Runnable) SOURCE_CLOSE.get(SOURCE_STAGE.get(s));
            // Sequential first: a stage with a stateful operation (sorted, limit) would otherwise evaluate it in
            // parallel, on the host's pool, to make its spliterator. Its stages then run as the copy's source does.
            s.sequential();
            Object source = s.spliterator();
            source = SeamsRt.asRun(source, (Program.Loader) copies.loader);
            Object made = (s instanceof java.util.stream.IntStream
                    ? copies.intStream.invoke(source, parallel)
                    : s instanceof java.util.stream.LongStream
                            ? copies.longStream.invoke(source, parallel)
                            : s instanceof java.util.stream.DoubleStream
                                    ? copies.doubleStream.invoke(source, parallel)
                                    : copies.stream.invoke(source, parallel));
            // The run's stream, passed back as the host's for the seam after the call to take.
            java.util.stream.BaseStream<?, ?> out =
                    (java.util.stream.BaseStream<?, ?>) SeamsRt.toHost(made, hostType(s));
            return close == null ? out : (java.util.stream.BaseStream<?, ?>) out.onClose(close);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * After a call that returned a stream, with java.util.concurrent outside: if it is the JDK's own pipeline and
     * parallel, the run ends {@code UNSUPPORTED}. Its work would go to the host's common pool, where whether the
     * program's code runs on a pool thread or all on the caller depends on the host's timing.
     */
    public static void parallelStreamOutside(java.util.stream.BaseStream<?, ?> s, String call) {
        refuseParallel(s, call);
    }

    /** {@link #parallelStreamOutside} for a stream of the run's copies (java.util inside): its work goes there too. */
    public static void parallelCopyOutside(Object s, String call) {
        refuseParallel(s, call);
    }

    /** Of the JDK's streams and the run's copies of them, also where one crossed between the two ({@code SplittableRandom.ints()}). */
    private static void refuseParallel(Object given, String call) {
        Object s = SeamsRt.crossedValue(given);
        if (HOST_PIPELINE != null && HOST_PIPELINE.isInstance(s)
                ? ((java.util.stream.BaseStream<?, ?>) s).isParallel()
                : s != null && Program.isCopy(s.getClass()) && copyParallel(s)) {
            refuse(call);
        }
    }

    /**
     * Before {@code Arrays.}{@code method}, one of the parallel ones that run the program's code, with
     * java.util.concurrent outside: the run ends {@code UNSUPPORTED} if part of the work would go to the host's pool.
     * {@code to} is -1 for the whole array.
     */
    public static void parallelArraysOutside(Object array, int from, int to, String method) {
        if (array == null) {
            return; // The JDK's NullPointerException.
        }
        int n = (to < 0 ? java.lang.reflect.Array.getLength(array) : to) - from;
        int onTheCaller =
                switch (method) {
                    case "parallelSort" -> MIN_ARRAY_SORT_GRAN;
                    case "parallelPrefix" -> MIN_PREFIX_PARTITION;
                    default -> 1; // parallelSetAll: a parallel stream over the indices.
                };
        if (n > onTheCaller) {
            refuse("java.util.Arrays." + method);
        }
    }

    /**
     * Before {@code map.}{@code method(threshold, ..)}, a bulk operation of a {@code ConcurrentHashMap}'s, with
     * java.util.concurrent outside: the same where the JDK would split the work ({@code batchFor}). A smaller map, or a
     * threshold of {@code Long.MAX_VALUE}, runs on the caller.
     */
    public static void parallelMapOutside(Object map, long threshold, String method) {
        if (map == null || threshold == Long.MAX_VALUE) {
            return;
        }
        long n;
        try {
            n = (long) map.getClass().getMethod("mappingCount").invoke(map);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (n > 1 && n >= threshold) {
            refuseCall("java.util.concurrent.ConcurrentHashMap." + method + " on a map that reaches its threshold");
        }
    }

    private static void refuse(String call) {
        refuseCall(call.startsWith("java.util.Arrays.parallel") ? call : "a parallel stream from " + call);
    }

    private static void refuseCall(String what) {
        unsupported(what
                + " runs on the JDK's common pool, outside the sandbox, where it starts"
                + " threads unseen. Bring it inside with treat(Treatment."
                + nz.rd.determino.Treatment.UNDER_TEST + ", \"java.util.concurrent.*\")");
    }

    private static Class<?> hostType(java.util.stream.BaseStream<?, ?> s) {
        return s instanceof java.util.stream.IntStream
                ? java.util.stream.IntStream.class
                : s instanceof java.util.stream.LongStream
                        ? java.util.stream.LongStream.class
                        : s instanceof java.util.stream.DoubleStream
                                ? java.util.stream.DoubleStream.class
                                : java.util.stream.Stream.class;
    }

    /** Whether a stream of the run's copies is parallel. */
    private static boolean copyParallel(Object s) {
        try {
            return (boolean) Class.forName(
                            Program.SURROGATE_BINARY + "java.util.stream.BaseStream",
                            false,
                            s.getClass().getClassLoader())
                    .getMethod("isParallel")
                    .invoke(s);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The run's copies of StreamSupport, the common pool and Arrays' parallel helpers, by the loader of the node. */
    static final class Copies {
        final java.lang.invoke.MethodHandle stream;
        final java.lang.invoke.MethodHandle intStream;
        final java.lang.invoke.MethodHandle longStream;
        final java.lang.invoke.MethodHandle doubleStream;
        final java.lang.invoke.MethodHandle invoke;
        final java.lang.invoke.MethodHandle commonParallelism;
        final ClassLoader loader;
        private final java.util.Map<String, java.lang.invoke.MethodHandle> constructors =
                new java.util.concurrent.ConcurrentHashMap<>();

        Copies(ClassLoader loader) throws ReflectiveOperationException {
            this.loader = loader;
            Class<?> support =
                    Class.forName(Program.SURROGATE.replace('/', '.') + "java.util.stream.StreamSupport", true, loader);
            // By name: with java.util inside, its parameters and results are the run's copies of the stream types.
            stream = streamSupport(support, "stream");
            intStream = streamSupport(support, "intStream");
            longStream = streamSupport(support, "longStream");
            doubleStream = streamSupport(support, "doubleStream");
            Class<?> task = Class.forName(
                    Program.SURROGATE.replace('/', '.') + "java.util.concurrent.ForkJoinTask", true, loader);
            invoke = TRUSTED.findVirtual(task, "invoke", java.lang.invoke.MethodType.methodType(Object.class))
                    .asType(java.lang.invoke.MethodType.methodType(Object.class, Object.class));
            Class<?> pool = Class.forName(
                    Program.SURROGATE.replace('/', '.') + "java.util.concurrent.ForkJoinPool", true, loader);
            commonParallelism = TRUSTED.findStatic(
                    pool, "getCommonPoolParallelism", java.lang.invoke.MethodType.methodType(int.class));
        }

        /** StreamSupport's {@code name(Spliterator, boolean)}, taking and giving objects. */
        private static java.lang.invoke.MethodHandle streamSupport(Class<?> support, String name)
                throws ReflectiveOperationException {
            for (java.lang.reflect.Method m : support.getMethods()) {
                if (m.getName().equals(name)
                        && m.getParameterCount() == 2
                        && m.getParameterTypes()[1] == boolean.class) {
                    return TRUSTED.unreflect(m)
                            .asType(java.lang.invoke.MethodType.methodType(Object.class, Object.class, boolean.class));
                }
            }
            throw new NoSuchMethodException(support.getName() + "." + name);
        }

        /** The constructor of a copy of a JDK class (by its own name) with {@code n} parameters, taking and giving objects. */
        java.lang.invoke.MethodHandle constructor(String jdkClass, int n) {
            return constructors.computeIfAbsent(jdkClass + "/" + n, k -> {
                try {
                    Class<?> c = Class.forName(Program.SURROGATE.replace('/', '.') + jdkClass, true, loader);
                    for (java.lang.reflect.Constructor<?> k2 : c.getDeclaredConstructors()) {
                        if (k2.getParameterCount() == n) {
                            return TRUSTED.unreflectConstructor(k2)
                                    .asType(java.lang.invoke.MethodType.genericMethodType(n));
                        }
                    }
                    throw new NoSuchMethodException(jdkClass + " with " + n + " parameters");
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    /**
     * The node's copies, if the run has its own common pool (java.util.concurrent inside); else null. Kept on the
     * node's loader, so they go when the run does (a map from loaders here would keep every run's classes: the
     * copies' method handles reach the loader).
     */
    private static Copies copies() {
        Ctx c = Engine.current();
        if (c == null) {
            return null;
        }
        Nodes.Node n = Machine.of(c).world.nodes.node(c);
        ClassLoader loader = n != null ? n.loader : Thread.currentThread().getContextClassLoader();
        if (!(loader instanceof Program.Loader l) || !l.program().commonPoolInside) {
            return null;
        }
        synchronized (l) {
            if (l.copies == null) {
                try {
                    l.copies = new Copies(loader);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("the run's copy of java.util.stream", e);
                }
            }
            return (Copies) l.copies;
        }
    }

    private static Copies copiesOrFail() {
        Copies copies = copies();
        if (copies == null) {
            throw new IllegalStateException("Arrays' parallel methods without the run's common pool");
        }
        return copies;
    }

    /** As Arrays.rangeCheck. */
    private static void rangeCheck(int length, int from, int to) {
        if (from > to) {
            throw new IllegalArgumentException("fromIndex(" + from + ") > toIndex(" + to + ")");
        }
        if (from < 0) {
            throw new ArrayIndexOutOfBoundsException(from);
        }
        if (to > length) {
            throw new ArrayIndexOutOfBoundsException(to);
        }
    }

    // Arrays.parallelSetAll, as the JDK's: a parallel IntStream over the indices, the run's.

    private static java.util.stream.IntStream indices(int n) {
        return (java.util.stream.IntStream)
                adoptStream(java.util.stream.IntStream.range(0, n).parallel());
    }

    public static <T> void arrays_parallelSetAll(T[] array, java.util.function.IntFunction<? extends T> generator) {
        java.util.Objects.requireNonNull(generator);
        indices(array.length).forEach(i -> array[i] = generator.apply(i));
    }

    public static void arrays_parallelSetAll(int[] array, java.util.function.IntUnaryOperator generator) {
        java.util.Objects.requireNonNull(generator);
        indices(array.length).forEach(i -> array[i] = generator.applyAsInt(i));
    }

    public static void arrays_parallelSetAll(long[] array, java.util.function.IntToLongFunction generator) {
        java.util.Objects.requireNonNull(generator);
        indices(array.length).forEach(i -> array[i] = generator.applyAsLong(i));
    }

    public static void arrays_parallelSetAll(double[] array, java.util.function.IntToDoubleFunction generator) {
        java.util.Objects.requireNonNull(generator);
        indices(array.length).forEach(i -> array[i] = generator.applyAsDouble(i));
    }

    // Arrays.parallelPrefix, as the JDK's: its ArrayPrefixHelpers task, the run's copy, on the run's common pool.

    private static void cumulate(String task, Object op, Object array, int length, int from, int to) {
        java.util.Objects.requireNonNull(op);
        rangeCheck(length, from, to);
        if (from < to) {
            Copies copies = copiesOrFail();
            try {
                copies.invoke.invoke(copies.constructor("java.util.ArrayPrefixHelpers$" + task, 5)
                        .invoke(null, op, array, from, to));
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public static <T> void arrays_parallelPrefix(T[] array, java.util.function.BinaryOperator<T> op) {
        cumulate("CumulateTask", op, array, array.length, 0, array.length);
    }

    public static <T> void arrays_parallelPrefix(T[] array, int from, int to, java.util.function.BinaryOperator<T> op) {
        cumulate("CumulateTask", op, array, array.length, from, to);
    }

    public static void arrays_parallelPrefix(long[] array, java.util.function.LongBinaryOperator op) {
        cumulate("LongCumulateTask", op, array, array.length, 0, array.length);
    }

    public static void arrays_parallelPrefix(long[] array, int from, int to, java.util.function.LongBinaryOperator op) {
        cumulate("LongCumulateTask", op, array, array.length, from, to);
    }

    public static void arrays_parallelPrefix(double[] array, java.util.function.DoubleBinaryOperator op) {
        cumulate("DoubleCumulateTask", op, array, array.length, 0, array.length);
    }

    public static void arrays_parallelPrefix(
            double[] array, int from, int to, java.util.function.DoubleBinaryOperator op) {
        cumulate("DoubleCumulateTask", op, array, array.length, from, to);
    }

    public static void arrays_parallelPrefix(int[] array, java.util.function.IntBinaryOperator op) {
        cumulate("IntCumulateTask", op, array, array.length, 0, array.length);
    }

    public static void arrays_parallelPrefix(int[] array, int from, int to, java.util.function.IntBinaryOperator op) {
        cumulate("IntCumulateTask", op, array, array.length, from, to);
    }

    // Arrays.parallelSort of objects, as the JDK's: one TimSort below the granularity or with a common pool of one,
    // else its ArraysParallelSortHelpers sorter, the run's copy, on the run's common pool. (Primitives' parallel sorts
    // call no code of the program's: left to the JDK, each one call.)

    private static final int MIN_ARRAY_SORT_GRAN = 1 << 13;

    /** The JDK's parallelPrefix cumulates up to this many elements on the calling thread. */
    private static final int MIN_PREFIX_PARTITION = 16;

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> void sortObjects(T[] a, int from, int to, java.util.Comparator<? super T> cmp) {
        rangeCheck(a.length, from, to);
        int n = to - from;
        Copies copies = copiesOrFail();
        try {
            int p = (int) copies.commonParallelism.invoke();
            if (n <= MIN_ARRAY_SORT_GRAN || p == 1) {
                if (cmp == null) {
                    java.util.Arrays.sort(a, from, to);
                } else {
                    java.util.Arrays.sort(a, from, to, cmp);
                }
            } else {
                java.util.Comparator<Object> c =
                        cmp != null ? (java.util.Comparator<Object>) cmp : (x, y) -> ((Comparable) x).compareTo(y);
                int g = n / (p << 2);
                Object work = java.lang.reflect.Array.newInstance(a.getClass().getComponentType(), n);
                copies.invoke.invoke(copies.constructor("java.util.ArraysParallelSortHelpers$FJObject$Sorter", 8)
                        .invoke(null, a, work, from, n, 0, g <= MIN_ARRAY_SORT_GRAN ? MIN_ARRAY_SORT_GRAN : g, c));
            }
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("rawtypes")
    public static void arrays_parallelSort(Comparable[] a) {
        sortObjects(a, 0, a.length, null);
    }

    @SuppressWarnings("rawtypes")
    public static void arrays_parallelSort(Comparable[] a, int from, int to) {
        sortObjects(a, from, to, null);
    }

    public static <T> void arrays_parallelSort(T[] a, java.util.Comparator<? super T> cmp) {
        sortObjects(a, 0, a.length, cmp);
    }

    public static <T> void arrays_parallelSort(T[] a, int from, int to, java.util.Comparator<? super T> cmp) {
        sortObjects(a, from, to, cmp);
    }
}
