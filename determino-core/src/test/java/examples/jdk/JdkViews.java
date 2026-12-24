package examples.jdk;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PushbackInputStream;
import java.io.Serializable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.AbstractCollection;
import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Scanner;
import java.util.Set;
import java.util.Spliterators;
import java.util.Vector;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * A thread's own writes, to fields and arrays, that the JDK's code then reads where nobody sees: in a class of the JDK's
 * that the program extends, by serialization, by a method handle, in what a callback was given. One thread, so each has
 * one answer.
 */
public final class JdkViews {
    private JdkViews() {}

    /** A list of the program's own: modCount is a field of the JDK's class, read by its iterator. */
    static final class Mine extends AbstractList<Integer> {
        final int[] of = new int[4];
        int size;

        @Override
        public Integer get(int i) {
            return of[i];
        }
        @Override
        public int size() {
            return size;
        }
        @Override
        public void add(int at, Integer v) {
            modCount++;
            of[size] = v;
            size++;
        }
    }

    public static String modCount() {
        Mine m = new Mine();
        m.add(1);
        m.add(2);
        Iterator<Integer> it = m.iterator();
        it.next();
        m.add(3);
        try {
            return "went on to " + it.next();
        } catch (ConcurrentModificationException e) {
            return "noticed";
        }
    }

    /** Inherited protected fields: written here, read and written there. */
    static final class Bytes extends ByteArrayOutputStream {
        void put(int b) { buf[count] = (byte) b; count++; }
        void back() { count = 0; }
    }

    public static String inheritedFields() {
        Bytes b = new Bytes();
        b.put('a');
        String one = b.toString() + b.size();
        b.write('b');
        b.put('c');
        String three = b + "" + b.size();
        b.back();
        b.write('d');
        return one + " " + three + " " + b + b.size();
    }

    static final class Pushed extends PushbackInputStream {
        Pushed(InputStream in) { super(in, 4); }
        void push(int b) { pos--; buf[pos] = (byte) b; }
    }

    public static String pushedBack() throws IOException {
        Pushed p = new Pushed(new ByteArrayInputStream(new byte[] {'z'}));
        p.push('y');
        p.push('x');
        return "" + (char) p.read() + (char) p.read() + (char) p.read();
    }

    static class Saved implements Serializable {
        int number;
        long wide;
        String text;
        int[] ints;
        transient int unsaved;
    }

    static byte[] save(Object o) throws IOException {
        ByteArrayOutputStream to = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(to)) {
            out.writeObject(o);
        }
        return to.toByteArray();
    }

    @SuppressWarnings("unchecked")
    static <T> T load(byte[] b) throws IOException, ClassNotFoundException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(b))) {
            return (T) in.readObject();
        }
    }

    public static String serialized() throws Exception {
        Saved s = new Saved();
        s.number = 1;
        s.wide = 2;
        s.text = "t";
        s.ints = new int[1];
        s.ints[0] = 3;
        Saved t = load(save(s));
        return t.number + " " + t.wide + " " + t.text + " " + t.ints[0];
    }

    /** Its own method, called from there, writes a field, and then has the default way write it. */
    static class Counted extends Saved {
        int times;

        private void writeObject(ObjectOutputStream out) throws IOException {
            times++;
            out.defaultWriteObject();
        }

        private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
            times = -5;
            in.defaultReadObject();
            times += 10;
        }
    }

    public static String serializedByItsMethod() throws Exception {
        Counted c = new Counted();
        c.times = 1;
        Counted d = load(save(c));
        return c.times + " " + d.times;
    }

    static class Nested implements Serializable {
        Inner inner = new Inner();
        int after;
    }

    static class Inner implements Serializable {
        transient Nested outer;

        private void writeObject(ObjectOutputStream out) throws IOException {
            outer.after = 7; // Of an object whose fields the JDK's code goes on to write, once this returns.
            out.defaultWriteObject();
        }
    }

    static class Arr implements Serializable {
        Object[] all = new Object[2];
    }

    static class Setter implements Serializable {
        transient Arr of;

        private void writeObject(ObjectOutputStream out) throws IOException {
            of.all[1] = "late";
        }
    }

    public static String writtenWhileSerialized() throws Exception {
        Arr a = new Arr();
        Setter s = new Setter();
        s.of = a;
        a.all[0] = s;
        a.all[1] = "early";
        return "" + JdkViews.<Arr>load(save(a)).all[1];
    }

    static class FirstOfTwo implements Serializable {
        First first = new First();
        Second second = new Second();
    }

    static class First implements Serializable {
        transient Second other;

        private void writeObject(ObjectOutputStream out) throws IOException {
            other.number = 7;
        }
    }

    static class Second implements Serializable {
        int number = 1;
    }

    /** A field of an object that serialization comes to next. */
    public static String fieldWrittenWhileSerialized() throws Exception {
        FirstOfTwo t = new FirstOfTwo();
        t.first.other = t.second;
        return "" + JdkViews.<FirstOfTwo>load(save(t)).second.number;
    }

    static final class Point {
        int x;
        Object o;

        int x() { return x; }
    }

    private static final MethodHandle GETTER, SETTER, X;

    static {
        try {
            GETTER = MethodHandles.lookup().findGetter(Point.class, "x", int.class);
            SETTER = MethodHandles.lookup().findSetter(Point.class, "x", int.class);
            X = MethodHandles.lookup().findVirtual(Point.class, "x", MethodType.methodType(int.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static String handles() throws Throwable {
        Point p = new Point();
        p.x = 1;
        int one = (int) GETTER.invoke(p);
        SETTER.invoke(p, 2);
        int two = p.x;
        p.x = 3;
        int three = (int) GETTER.invokeWithArguments(p);
        p.x = 4;
        MethodHandle later = MethodHandles.insertArguments(GETTER, 0, p);
        int four = (int) later.invoke();
        p.x = 5;
        int five = (int) X.invoke(p);
        return one + " " + two + " " + three + " " + four + " " + five;
    }

    record R(int a, String b, int[] c) {}

    public static String records() {
        R r = new R(1, "b", null);
        Set<R> set = new HashSet<>();
        set.add(r);
        return List.of(r) + " " + set.contains(new R(1, "b", null)) + " " + Objects.hash(r) + " " + Map.of(r, 1).get(new R(1, "b", null));
    }

    /** The program's collection given to a copy's or the JDK's constructors and bulk methods. */
    static final class Two extends AbstractCollection<String> {
        @Override
        public Iterator<String> iterator() {
            return List.of("a", "b").iterator();
        }
        @Override
        public int size() {
            return 2;
        }
        @Override public Object[] toArray() {
            Object[] array = new Object[2];
            array[0] = "a";
            array[1] = "b";
            return array;
        }
    }

    public static String copied() {
        List<Object> all = new ArrayList<>();
        all.add(new CopyOnWriteArrayList<>(new Two()));
        CopyOnWriteArrayList<String> w = new CopyOnWriteArrayList<>();
        w.addAll(new Two());
        w.addAll(1, new Two());
        all.add(w);
        all.add(new Vector<>(new Two()));
        all.add(new ArrayDeque<>(new Two()));
        all.add(new LinkedBlockingDeque<>(new Two()));
        all.add(new PriorityBlockingQueue<>(new Two()));
        all.add(new LinkedList<>(new Two()));
        all.add(new CopyOnWriteArraySet<>(new Two()));
        return all.toString();
    }

    /** An operator that writes an array the JDK's code is going over. */
    public static String whileGoneOver() {
        Integer[] a = new Integer[3];
        a[0] = 1; a[1] = 2; a[2] = 3;
        List<Integer> l = Arrays.asList(a);
        List<Integer> seen = new ArrayList<>();
        l.forEach(i -> { seen.add(i); if (i < 10) { a[2] = 30; } });
        int[] b = new int[3];
        Arrays.setAll(b, i -> { if (i == 0) { b[2] = 5; } return b[i] + i; });
        Arrays.sort(a, (x, y) -> y - x);
        return seen + " " + Arrays.toString(b) + " " + Arrays.toString(a);
    }

    /** A comparator that writes, by a method that has no array in its descriptor. */
    public static String comparing() {
        int[] calls = new int[1];
        List<Integer> l = new ArrayList<>(List.of(3, 1, 2));
        l.sort(new Comparator<Integer>() {
            @Override
            public int compare(Integer x, Integer y) {
                calls[0]++;
                return x - y;
            }
        });
        return l + " " + (calls[0] > 0) + " " + IntStream.of(calls).anyMatch(i -> i > 0);
    }

    /** One whose method has no array in its descriptor, and writes one the JDK's code holds. */
    public static String byAField() {
        char[] text = new char[2];
        text[0] = 'a'; text[1] = 'b';
        CharSequence s = java.nio.CharBuffer.wrap(text);
        Runnable r = () -> text[1] = 'c';
        Iterator<Integer> it = new Iterator<>() {
            int n;
            @Override public boolean hasNext() { if (n == 1) { r.run(); } return n < 1; }
            @Override
            public Integer next() {
                return n++;
            }
        };
        String joined = Stream.concat(
                        StreamSupport.stream(Spliterators.spliteratorUnknownSize(it, 0), false).map(i -> "" + i),
                        s.chars().mapToObj(i -> "" + (char) i))
                .collect(Collectors.joining());
        return joined;
    }

    /** Its method writes what it was given, and throws: the JDK's code catches it and keeps what was given. */
    public static String thrown() throws IOException {
        ByteArrayOutputStream end = new ByteArrayOutputStream();
        boolean[] failed = new boolean[1];
        OutputStream mine = new OutputStream() {
            @Override
            public void write(int b) {
                end.write(b);
            }
            @Override public void write(byte[] b, int off, int len) throws IOException {
                if (!failed[0]) {
                    failed[0] = true;
                    b[off] = 'X';
                    throw new IOException("once");
                }
                end.write(b, off, len);
            }
        };
        BufferedOutputStream out = new BufferedOutputStream(mine);
        PrintStream p = new PrintStream(out);
        p.write('a');
        p.write('b');
        p.flush();
        p.write('c');
        p.flush();
        return end + " " + p.checkError();
    }

    /** Its method fills what it was given, and throws: the JDK's code catches it and reads what there is. */
    public static String filledThenThrown() {
        Scanner in = new Scanner(new Readable() {
            @Override public int read(java.nio.CharBuffer to) throws IOException {
                char[] into = to.array();
                int at = to.position();
                to.position(at + 2);
                into[at] = 'a';
                into[at + 1] = 'b';
                throw new IOException("no more");
            }
        });
        return in.next();
    }

    /** As {@link #filledThenThrown}, with an exception made before. */
    public static String filledThenThrownOneMadeBefore() {
        IOException made = new IOException("no more");
        Scanner in = new Scanner(new Readable() {
            @Override public int read(java.nio.CharBuffer to) throws IOException {
                char[] into = to.array();
                int at = to.position();
                to.position(at + 2);
                into[at] = 'a';
                into[at + 1] = 'b';
                throw made;
            }
        });
        return in.next();
    }

    /** As {@link #filledThenThrown}: the JVM throws, and what the method then does throws another. */
    public static String filledThenFailed() {
        int[] none = new int[0];
        Scanner in = new Scanner(new Readable() {
            @Override public int read(java.nio.CharBuffer to) throws IOException {
                char[] into = to.array();
                int at = to.position();
                to.position(at + 1);
                try {
                    into[at] = 'a';
                    return none[0];
                } finally {
                    throwIt(into, at);
                }
            }

            private void throwIt(char[] into, int at) throws IOException {
                into[at] = 'c';
                throw MADE;
            }
        });
        return in.next();
    }

    static final IOException MADE = new IOException("no more");

    /** As {@link #filledThenThrownOneMadeBefore}, in a synchronized method. */
    public static String filledThenThrownWithALock() {
        IOException made = new IOException("no more");
        Scanner in = new Scanner(new Readable() {
            @Override
            public synchronized int read(java.nio.CharBuffer to) throws IOException {
                char[] into = to.array();
                into[to.position()] = 'a';
                to.position(to.position() + 1);
                throw made;
            }
        });
        return in.next();
    }

    /** As {@link #filledThenThrown}, thrown by a method it calls. */
    public static String filledThenAMethodThrew() {
        Scanner in = new Scanner(new Readable() {
            @Override public int read(java.nio.CharBuffer to) throws IOException {
                char[] into = to.array();
                int at = to.position();
                to.position(at + 2);
                into[at] = 'a';
                into[at + 1] = 'b';
                fail();
                return 2;
            }

            private void fail() throws IOException {
                throw new IOException("no more");
            }
        });
        return in.next();
    }

    /** A copy by the clone() it inherits, called from a method of another name. */
    public static String cloned() throws Exception {
        class C implements Cloneable {
            int n;
            int[] a = new int[1];
            C copy() throws CloneNotSupportedException { return (C) clone(); }
        }
        C c = new C();
        c.n = 4;
        c.a[0] = 5;
        C d = c.copy();
        return d.n + " " + d.a[0] + " " + c.a.clone()[0];
    }

    /** Fields the JDK's constructor or method of a class extended writes, over one still waiting. */
    static final class Buffered extends BufferedInputStream {
        Buffered(InputStream in) { super(in, 4); }
        void again() { pos = 0; }
        int at() { return pos; }
    }

    public static String overwritten() throws IOException {
        Buffered b = new Buffered(new ByteArrayInputStream(new byte[] {'a', 'b', 'c'}));
        b.read();
        b.read();
        b.again();
        String s = "" + (char) b.read() + b.at();
        return s + (char) b.read() + b.at();
    }

    /** The JDK's code writes an array between two reads of a loop. */
    public static String readRoundAFill() {
        int[] a = {5, 6};
        String seen = "";
        for (int i = 0; i < 4; i++) {
            seen += a[0];
            Arrays.fill(a, i);
        }
        return seen;
    }

    /** As {@link #readRoundAFill}, through a list that shows the array. */
    public static String readRoundASet() {
        Integer[] a = {5, 6};
        List<Integer> shows = Arrays.asList(a);
        String seen = "";
        for (int i = 0; i < 4; i++) {
            seen += a[0];
            shows.set(0, i);
        }
        return seen;
    }

    /** As {@link #readRoundAFill}: between two calls of the lambda that reads it. */
    public static String readByACallback() {
        int[] a = {5, 6, 7};
        int[] sum = new int[1];
        Arrays.setAll(a, i -> {
            sum[0] += a[0];
            return 1;
        });
        return "" + sum[0];
    }

    static class Log extends ArrayList<Integer> {
        int changes() {
            return modCount;
        }
    }

    /** As {@link #readRoundAFill}, a field that the JDK's class changes. */
    public static String readRoundAnAdd() {
        Log log = new Log();
        String seen = "";
        for (int i = 0; i < 4; i++) {
            seen += log.changes();
            log.add(i);
        }
        return seen;
    }

    /** Two reads of an element that another thread writes, the first through a list that shows the array. */
    public static String readThroughAView() throws InterruptedException {
        Integer[] a = {0, 0};
        List<Integer> shows = Arrays.asList(a);
        Thread writer = new Thread(() -> a[0] = 1);
        writer.start();
        int first = shows.get(0), second = a[0];
        writer.join();
        return first + " " + second;
    }

    public static String readThroughAnIterator() throws InterruptedException {
        Integer[] a = {0};
        var shows = Arrays.asList(a).iterator();
        Thread writer = new Thread(() -> a[0] = 1);
        writer.start();
        int first = shows.next(), second = a[0];
        writer.join();
        return first + " " + second;
    }

    public static String readThroughABuffer() throws InterruptedException {
        byte[] a = {0};
        var shows = java.nio.ByteBuffer.wrap(a);
        Thread writer = new Thread(() -> a[0] = 1);
        writer.start();
        int first = shows.get(0), second = a[0];
        writer.join();
        return first + " " + second;
    }

    static int x, y;

    /** Store buffering, with a call between, in each thread, that is given an object: {@code add} is no fence on a machine. */
    public static String storeThenAddThenLoad() throws InterruptedException {
        x = y = 0;
        int[] seen = new int[2];
        Thread one = new Thread(() -> {
            List<Object> list = new ArrayList<>();
            x = 1;
            list.add("");
            seen[0] = y;
        });
        Thread two = new Thread(() -> {
            List<Object> list = new ArrayList<>();
            y = 1;
            list.add("");
            seen[1] = x;
        });
        one.start();
        two.start();
        one.join();
        two.join();
        return seen[0] + " " + seen[1];
    }
}
