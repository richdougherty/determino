package examples.jdk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** One thread writes to an object that isn't thread-safe and another reads it, with nothing ordering them. */
public final class UnorderedUses {
    private UnorderedUses() {}

    private interface Read {
        String get();
    }

    private static String race(Runnable write, Read read) throws InterruptedException {
        Thread writer = new Thread(write);
        writer.start();
        String seen = read.get();
        writer.join();
        return seen;
    }

    public static String list() throws InterruptedException {
        List<Integer> list = new ArrayList<>();
        return race(() -> list.add(1), () -> list.isEmpty() ? "none" : "1");
    }

    public static String listByItsClass() throws InterruptedException {
        ArrayList<Integer> list = new ArrayList<>();
        return race(() -> list.add(1), () -> list.size() == 0 ? "none" : "1");
    }

    public static String iterated() throws InterruptedException {
        List<Integer> list = new ArrayList<>();
        Iterator<Integer> i = list.iterator();
        return race(() -> list.add(1), () -> i.hasNext() ? "1" : "none");
    }

    private static final class Own extends ArrayList<Integer> {
        private static final long serialVersionUID = 1;
    }

    public static String inherited() throws InterruptedException {
        Own list = new Own();
        return race(() -> list.add(1), () -> list.isEmpty() ? "none" : "1");
    }

    static final class Cell {
        private int value;

        void set(int v) {
            value = v;
        }

        int get() {
            return value;
        }
    }

    public static String cell() throws InterruptedException {
        Cell c = new Cell();
        return race(() -> c.set(1), () -> c.get() == 0 ? "none" : "1");
    }

    /** What asks a list for its text, its hash or whether it equals another, by {@code how}. */
    public static String asked(String how) throws InterruptedException {
        ArrayList<Integer> list = new ArrayList<>();
        List<List<Integer>> holder = new ArrayList<>(List.of(list));
        List<Integer> one = List.of(1);
        return race(() -> list.add(1), () -> switch (how) {
            case "concatenated" -> "" + list;
            case "valueOf" -> String.valueOf(list);
            case "append" -> new StringBuilder().append(list).toString();
            case "format" -> String.format("%s", list);
            case "held" -> holder.toString();
            case "hash" -> "" + (Objects.hash(list) == Objects.hash(one));
            case "heldHash" -> "" + (holder.hashCode() == List.of(one).hashCode());
            case "equals" -> "" + one.equals(list);
            case "objectsEquals" -> "" + Objects.equals(one, list);
            case "heldEquals" -> "" + holder.equals(List.of(one));
            default -> throw new IllegalArgumentException(how);
        });
    }

    private interface Name {}

    /** A program's class, with its own interface, that the JDK's code compares and hashes. */
    private static final class Named extends java.util.AbstractSet<Integer> implements Name {
        @Override
        public java.util.Iterator<Integer> iterator() {
            return List.<Integer>of().iterator();
        }

        @Override
        public int size() {
            return 0;
        }
    }

    /** Comparisons that don't look into the list, and what makes its own hash. */
    public static String notAsked() throws InterruptedException {
        ArrayList<Integer> list = new ArrayList<>();
        ArrayDeque<Integer> deque = new ArrayDeque<>();
        return race(
                () -> {
                    list.add(1);
                    deque.add(1);
                },
                () -> {
                    boolean any = new Named().equals(list) || Objects.equals(new Named(), Set.of()) || Objects.equals(null, list) || Objects.equals(list, "a") || Objects.equals(list, list);
                    any |= Set.of(1).equals(list) || "a".equals(list) || Objects.equals(deque, new ArrayDeque<>());
                    return any + " " + (Objects.hashCode(deque) == deque.hashCode());
                });
    }

    /** Two threads each take the next of one iterator: with no lock, under one, or the second after the first has ended. */
    public static String iteratorShared(String how) throws InterruptedException {
        java.util.Iterator<Integer> i = new java.util.ArrayList<>(java.util.List.of(1, 2)).iterator();
        int[] took = new int[1];
        Thread t = new Thread(() -> {
            if (how.equals("locked")) {
                synchronized (took) {
                    took[0] = i.next();
                }
            } else {
                took[0] = i.next();
            }
        });
        t.start();
        if (how.equals("joined")) {
            t.join();
        }
        int mine;
        if (how.equals("locked")) {
            synchronized (took) {
                mine = i.next();
            }
        } else {
            mine = i.next();
        }
        t.join();
        return took[0] + " " + mine;
    }

    private static volatile int passed, other;

    /** Two races, one on each list: a run ends at the first it meets, which hides the other. */
    public static String twoRaces() throws InterruptedException {
        java.util.List<Integer> one = new java.util.ArrayList<>(), two = new java.util.LinkedList<>();
        Object lock = new Object();
        Thread a = new Thread(() -> {
            two.add(1);
            synchronized (lock) {
                one.size();
                int seen = other;
                one.add(seen);
                two.add(2);
            }
        });
        Thread b = new Thread(() -> {
            one.size();
            passed = 1;
            two.add(3);
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return "ended";
    }

    /** A thread clears a list by a method reference, while the first thread adds to it. */
    public static String byReference() throws InterruptedException {
        java.util.List<Integer> list = new java.util.ArrayList<>();
        Thread t = new Thread(list::clear);
        t.start();
        list.add(1);
        t.join();
        return "ended";
    }
}
