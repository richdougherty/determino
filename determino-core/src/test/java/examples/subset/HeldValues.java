package examples.subset;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/** What a library keeps in the JDK's holders of objects, whose own code isn't the run's copy: it comes back as itself. */
public class HeldValues {
    private static <T> String twice(Supplier<T> s, Consumer<T> c) {
        ThreadLocal<T> l = ThreadLocal.withInitial(s);
        c.accept(l.get());
        c.accept(l.get());
        return l.get().getClass().getSimpleName() + (l.get() == l.get()) + l.get();
    }

    public static String arrayList() {
        return twice(() -> new ArrayList<Integer>(), l -> l.add(1));
    }

    public static String arrayListRef() {
        ThreadLocal<List<Integer>> l = ThreadLocal.withInitial(ArrayList::new);
        l.get().add(1);
        l.get().add(2);
        return l.get() + "";
    }

    public static String hashMap() {
        return twice(() -> new HashMap<Integer, Integer>(), l -> l.put(l.size(), 1));
    }

    public static String hashtable() {
        return twice(() -> new Hashtable<Integer, Integer>(), l -> l.put(l.size(), 1));
    }

    public static String vector() {
        return twice(() -> new Vector<Integer>(), l -> l.add(1));
    }

    public static String properties() {
        return twice(() -> new Properties(), l -> l.put("a" + l.size(), "1"));
    }

    public static String bits() {
        return twice(() -> new BitSet(), l -> l.set(l.length()));
    }

    public static String deque() {
        return twice(() -> new ArrayDeque<Integer>(), l -> l.add(1));
    }

    public static String queue() {
        return twice(() -> new ConcurrentLinkedQueue<Integer>(), l -> l.add(1));
    }

    public static String enumMap() {
        return twice(() -> new EnumMap<TimeUnit, Integer>(TimeUnit.class), l -> l.put(TimeUnit.values()[l.size()], 1));
    }

    public static String joiner() {
        return twice(() -> new StringJoiner(","), l -> l.add("a"));
    }

    public static String atomic() {
        return twice(() -> new AtomicInteger(), l -> l.incrementAndGet());
    }

    public static String date() {
        return twice(() -> new Date(5), l -> l.setTime(l.getTime() + 1));
    }

    public static String calendar() {
        ThreadLocal<Calendar> l = ThreadLocal.withInitial(() -> new GregorianCalendar(2020, 1, 2));
        l.get().add(Calendar.DATE, 1);
        l.get().add(Calendar.DATE, 1);
        return l.get().get(Calendar.DATE) + "" + (l.get() == l.get());
    }

    public static String scanner() {
        ThreadLocal<Scanner> l = ThreadLocal.withInitial(() -> new Scanner("a b c"));
        return l.get().next() + l.get().next() + (l.get() == l.get());
    }

    public static String iterator() {
        ThreadLocal<Iterator<Integer>> l =
                ThreadLocal.withInitial(() -> List.of(1, 2, 3).iterator());
        return l.get().next() + "" + l.get().next() + (l.get() == l.get());
    }

    public static String random() {
        ThreadLocal<Random> l = ThreadLocal.withInitial(() -> new Random(5));
        return l.get().nextInt() + " " + l.get().nextInt() + (l.get() == l.get());
    }

    public static String locale() {
        return twice(() -> Locale.FRANCE, l -> {});
    }

    public static String uuid() {
        return twice(() -> new UUID(1, 2), l -> {});
    }

    public static String unit() {
        return twice(() -> TimeUnit.DAYS, l -> {});
    }

    public static String unitSame() {
        ThreadLocal<TimeUnit> l = ThreadLocal.withInitial(() -> TimeUnit.DAYS);
        return (l.get() == TimeUnit.DAYS) + "" + (l.get() == l.get());
    }

    public static String optionalHolds() {
        ArrayList<Integer> a = new ArrayList<>();
        ThreadLocal<Optional<List<Integer>>> l = ThreadLocal.withInitial(() -> Optional.of(a));
        l.get().get().add(3);
        l.get().get().add(4);
        return a + "" + l.get().get() + (l.get().get() == a) + (l.get().equals(Optional.of(a)));
    }

    public static String arraysOf() {
        ThreadLocal<List<Integer>[]> l = ThreadLocal.withInitial(() -> new List[] {new ArrayList<Integer>()});
        l.get()[0].add(1);
        l.get()[0].add(1);
        return l.get()[0] + "" + (l.get() == l.get());
    }

    public static String listOfLists() {
        ThreadLocal<List<List<Integer>>> l = ThreadLocal.withInitial(() -> {
            List<List<Integer>> x = new ArrayList<>();
            x.add(new LinkedList<>());
            return x;
        });
        l.get().get(0).add(1);
        return l.get() + "" + (l.get().get(0) == l.get().get(0));
    }

    public static String setTo() {
        ThreadLocal<Object> l = new ThreadLocal<>();
        Vector<Integer> v = new Vector<>();
        l.set(v);
        v.add(1);
        Hashtable<Integer, Integer> h = new Hashtable<>();
        ThreadLocal<Object> m = new InheritableThreadLocal<>();
        m.set(h);
        h.put(1, 2);
        return (l.get() == v) + "" + (m.get() == h) + l.get() + m.get();
    }

    public static String subclassed() {
        ThreadLocal<Vector<Integer>> l = new ThreadLocal<>() {
            protected Vector<Integer> initialValue() {
                return new Vector<>();
            }
        };
        l.get().add(1);
        l.get().add(2);
        return l.get() + "" + (l.get() == l.get());
    }

    public static String softly() {
        Vector<Integer> v = new Vector<>();
        Optional<Vector<Integer>> o = Optional.of(v);
        var r = new java.lang.ref.WeakReference<>(o);
        var q = new java.lang.ref.SoftReference<>(v);
        q.get().add(1);
        return (r.get() == o) + "" + (q.get() == v) + v;
    }

    static final ClassValue<Vector<String>> CV = new ClassValue<>() {
        protected Vector<String> computeValue(Class<?> c) {
            return new Vector<>(List.of(c.getSimpleName()));
        }
    };

    public static String classValue() {
        CV.get(String.class).add("x");
        return CV.get(String.class) + "" + (CV.get(String.class) == CV.get(String.class));
    }
}
