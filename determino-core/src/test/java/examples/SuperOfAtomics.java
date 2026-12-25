package examples;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicMarkableReference;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.concurrent.atomic.DoubleAccumulator;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.StampedLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Subclasses of the JDK's atomics that call {@code super}'s methods. Each hands over a plain write through one: a thread that
 * finds the atomic set sees the write, so {@code found 0} is wrong.
 */
public class SuperOfAtomics {
    static class Ref extends AtomicReference<Object> {
        void put() {
            super.set("set");
        }

        void swap() {
            super.compareAndSet(null, "set");
        }

        boolean isSet() {
            return super.get() != null;
        }
    }

    static class DeeperRef extends Ref {
        void putDeeper() {
            super.set("set");
        }

        boolean isSetDeeper() {
            return super.get() != null;
        }
    }

    static class Int extends AtomicInteger {
        void put() {
            super.set(1);
        }

        void add() {
            super.set(super.get() + 1);
        }

        boolean isSet() {
            return super.get() != 0;
        }

        @Override
        public int intValue() {
            return super.intValue() * 10;
        }
    }

    static class Long1 extends AtomicLong {
        void put() {
            super.lazySet(1);
        }

        boolean isSet() {
            return super.getAcquire() != 0;
        }
    }

    static class Bool extends AtomicBoolean {
        void put() {
            super.set(true);
        }

        boolean isSet() {
            return super.get();
        }
    }

    static class Ints extends AtomicIntegerArray {
        Ints() {
            super(1);
        }

        void put() {
            super.set(0, 1);
        }

        boolean isSet() {
            return super.get(0) != 0;
        }
    }

    static class Adder extends LongAdder {
        @Override
        public void increment() {
            super.increment();
        }

        @Override
        public long sum() {
            return super.sum();
        }
    }

    static class Stamped extends StampedLock {
        @Override
        public long writeLock() {
            return super.writeLock();
        }

        @Override
        public void unlockWrite(long stamp) {
            super.unlockWrite(stamp);
        }
    }

    static class Longs extends AtomicLongArray {
        Longs() {
            super(1);
        }

        void put() {
            super.set(0, 1);
        }

        boolean isSet() {
            return super.get(0) != 0;
        }
    }

    static class Refs extends AtomicReferenceArray<Object> {
        Refs() {
            super(1);
        }

        void put() {
            super.set(0, "set");
        }

        boolean isSet() {
            return super.get(0) != null;
        }
    }

    static class Stamp extends AtomicStampedReference<Object> {
        Stamp() {
            super(null, 0);
        }

        void put() {
            super.set("set", 1);
        }

        boolean isSet() {
            return super.getStamp() == 1;
        }
    }

    static class Mark extends AtomicMarkableReference<Object> {
        Mark() {
            super(null, false);
        }

        void put() {
            super.set("set", true);
        }

        boolean isSet() {
            return super.isMarked();
        }
    }

    static class Doubles extends DoubleAdder {
        void put() {
            super.add(1);
        }

        boolean isSet() {
            return super.sum() != 0;
        }
    }

    static class MaxLong extends LongAccumulator {
        MaxLong() {
            super(Long::max, 0);
        }

        void put() {
            super.accumulate(1);
        }

        boolean isSet() {
            return super.get() != 0;
        }
    }

    static class MaxDouble extends DoubleAccumulator {
        MaxDouble() {
            super(Double::max, 0);
        }

        void put() {
            super.accumulate(1);
        }

        boolean isSet() {
            return super.get() != 0;
        }
    }

    static class Referred extends AtomicReference<Object> {
        void put() {
            Consumer<Object> set = super::set;
            set.accept("set");
        }

        boolean isSet() {
            java.util.function.Supplier<Object> get = super::get;
            return get.get() != null;
        }
    }

    static int data;

    private static String handOver(Runnable put, BooleanSupplier isSet) throws InterruptedException {
        data = 0;
        String[] read = new String[1];
        Thread a = new Thread(
                () -> {
                    data = 1;
                    put.run();
                },
                "a");
        Thread b = new Thread(() -> read[0] = isSet.getAsBoolean() ? "found " + data : "none", "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return read[0];
    }

    public static String ref() throws InterruptedException {
        Ref r = new Ref();
        return handOver(r::put, r::isSet);
    }

    public static String refSwapped() throws InterruptedException {
        Ref r = new Ref();
        return handOver(r::swap, r::isSet);
    }

    public static String deeperRef() throws InterruptedException {
        DeeperRef r = new DeeperRef();
        return handOver(r::putDeeper, r::isSetDeeper);
    }

    public static String integer() throws InterruptedException {
        Int i = new Int();
        return handOver(i::put, i::isSet);
    }

    /** By the override, which calls {@code super}'s. */
    public static String intValue() throws InterruptedException {
        Int i = new Int();
        return handOver(i::put, () -> i.intValue() == 10);
    }

    /** The same through the JDK's type. */
    public static String intValueByTheJdksType() throws InterruptedException {
        AtomicInteger i = new Int();
        return handOver(() -> i.set(1), () -> i.intValue() == 10);
    }

    public static String longInteger() throws InterruptedException {
        Long1 l = new Long1();
        return handOver(l::put, l::isSet);
    }

    public static String bool() throws InterruptedException {
        Bool b = new Bool();
        return handOver(b::put, b::isSet);
    }

    public static String array() throws InterruptedException {
        Ints i = new Ints();
        return handOver(i::put, i::isSet);
    }

    public static String adder() throws InterruptedException {
        Adder a = new Adder();
        return handOver(a::increment, () -> a.sum() != 0);
    }

    /** A lock's: the plain write under it is seen by the thread that has it next. */
    public static String stampedLock() throws InterruptedException {
        Stamped lock = new Stamped();
        boolean[] set = new boolean[1];
        return handOver(
                () -> {
                    long s = lock.writeLock();
                    set[0] = true;
                    lock.unlockWrite(s);
                },
                () -> {
                    long s = lock.writeLock();
                    boolean is = set[0];
                    lock.unlockWrite(s);
                    return is;
                });
    }

    public static String longs() throws InterruptedException {
        Longs a = new Longs();
        return handOver(a::put, a::isSet);
    }

    public static String refs() throws InterruptedException {
        Refs a = new Refs();
        return handOver(a::put, a::isSet);
    }

    public static String stamp() throws InterruptedException {
        Stamp a = new Stamp();
        return handOver(a::put, a::isSet);
    }

    public static String mark() throws InterruptedException {
        Mark a = new Mark();
        return handOver(a::put, a::isSet);
    }

    public static String doubles() throws InterruptedException {
        Doubles a = new Doubles();
        return handOver(a::put, a::isSet);
    }

    public static String maxLong() throws InterruptedException {
        MaxLong a = new MaxLong();
        return handOver(a::put, a::isSet);
    }

    public static String maxDouble() throws InterruptedException {
        MaxDouble a = new MaxDouble();
        return handOver(a::put, a::isSet);
    }

    /** By references to {@code super}'s methods. */
    public static String referred() throws InterruptedException {
        Referred r = new Referred();
        return handOver(r::put, r::isSet);
    }

    public static String text() throws InterruptedException {
        AtomicInteger i = new AtomicInteger();
        return handOver(() -> i.set(1), () -> i.toString().equals("1"));
    }

    public static String concatenated() throws InterruptedException {
        AtomicReference<String> r = new AtomicReference<>("");
        return handOver(() -> r.set("set"), () -> ("" + r).equals("set"));
    }

    public static String formatted() throws InterruptedException {
        AtomicBoolean b = new AtomicBoolean();
        return handOver(() -> b.compareAndSet(false, true), () -> String.format("%s", b).equals("true"));
    }

    public static String inAList() throws InterruptedException {
        AtomicLong l = new AtomicLong();
        java.util.List<Object> list = java.util.List.of(l);
        return handOver(() -> l.set(1), () -> list.toString().equals("[1]"));
    }

    public static String arraysText() throws InterruptedException {
        AtomicIntegerArray a = new AtomicIntegerArray(2);
        return handOver(() -> a.set(1, 1), () -> a.toString().equals("[0, 1]"));
    }

    public static String byteValue() throws InterruptedException {
        AtomicInteger i = new AtomicInteger();
        return handOver(() -> i.set(1), () -> i.byteValue() == 1);
    }

    public static String subclassesText() throws InterruptedException {
        Int i = new Int();
        return handOver(i::put, () -> i.toString().equals("1"));
    }

    public static String asANumber() throws InterruptedException {
        AtomicLong l = new AtomicLong();
        Number n = l;
        return handOver(() -> l.set(1), () -> n.intValue() == 1);
    }

    /** Each thread sets one and looks at the other's text: one of them, at least, sees the other's. */
    public static String eachSetsOne() throws InterruptedException {
        LongAdder x = new LongAdder();
        LongAdder y = new LongAdder();
        String[] read = new String[2];
        Thread a = new Thread(
                () -> {
                    x.increment();
                    read[0] = "" + y;
                },
                "a");
        Thread b = new Thread(
                () -> {
                    y.increment();
                    read[1] = "" + x;
                },
                "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return read[0] + " " + read[1];
    }

    /** One sets an atomic and looks at the adder's text, the other adds and reads the atomic: one of them sees the other's. */
    public static String setAndAdd() throws InterruptedException {
        AtomicInteger set = new AtomicInteger();
        LongAdder adder = new LongAdder();
        String[] read = new String[2];
        Thread a = new Thread(
                () -> {
                    set.set(1);
                    read[0] = "" + adder;
                },
                "a");
        Thread b = new Thread(
                () -> {
                    adder.increment();
                    read[1] = "" + set.get();
                },
                "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return read[0] + " " + read[1];
    }

    /** A plain read after the look at an atomic's text, which it comes after. */
    public static String setLookRead() throws InterruptedException {
        AtomicInteger set = new AtomicInteger();
        AtomicInteger looked = new AtomicInteger();
        data = 0;
        String[] read = new String[2];
        Thread a = new Thread(
                () -> {
                    set.set(1);
                    String text = "" + looked;
                    read[0] = "" + data;
                },
                "a");
        Thread b = new Thread(
                () -> {
                    data = 1;
                    read[1] = "" + set.getAndAdd(0);
                },
                "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return read[0] + " " + read[1];
    }

    private static String listHandedOver(Runnable set, BooleanSupplier isSet) throws InterruptedException {
        java.util.List<Object> list = new java.util.ArrayList<>();
        String[] read = {"none"};
        Thread a = new Thread(
                () -> {
                    list.add("one");
                    set.run();
                },
                "a");
        Thread b = new Thread(
                () -> {
                    if (isSet.getAsBoolean()) {
                        read[0] = "size " + list.size();
                    }
                },
                "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return read[0];
    }

    /** A list that isn't thread-safe, used by one thread and then by another that finds the atomic set. */
    public static String listByText() throws InterruptedException {
        AtomicBoolean set = new AtomicBoolean();
        return listHandedOver(() -> set.set(true), () -> set.toString().equals("true"));
    }

    public static String listByConcatenation() throws InterruptedException {
        AtomicReference<String> set = new AtomicReference<>("");
        return listHandedOver(() -> set.set("set"), () -> ("" + set).equals("set"));
    }

    public static String listByArraysText() throws InterruptedException {
        AtomicIntegerArray set = new AtomicIntegerArray(2);
        return listHandedOver(() -> set.set(1, 1), () -> set.toString().equals("[0, 1]"));
    }

    public static String listBySuper() throws InterruptedException {
        Bool set = new Bool();
        return listHandedOver(set::put, set::isSet);
    }

    /** A thread's text of an atomic that it has just set, by a store that may still wait in its CPU's buffer. */
    public static String ownStore() throws InterruptedException {
        AtomicInteger i = new AtomicInteger();
        Thread other = new Thread(i::get, "other");
        other.start();
        i.lazySet(1);
        String joined = "" + i;
        i.lazySet(2);
        String both = joined + " " + i;
        other.join();
        return both;
    }

    /** Two threads that each read and then set: one's addition can be lost, if the calls are places to switch threads. */
    public static String lost() throws InterruptedException {
        Int i = new Int();
        Thread a = new Thread(i::add, "a");
        Thread b = new Thread(i::add, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        return "" + i.get();
    }

    /** What an override gives, through the JDK's types. */
    public static String overridden() {
        AtomicInteger i = new Int();
        i.set(4);
        Number n = i;
        return i.intValue() + " " + n.intValue() + " " + i.get();
    }
}
