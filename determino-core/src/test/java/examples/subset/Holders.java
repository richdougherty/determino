package examples.subset;

import java.util.AbstractList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** A library, not stepped inside, whose classes a program extends: what one thread hands over through it, another reads. */
public class Holders {
    /** Makes its value once, by the program's code, as Commons Lang's {@code LazyInitializer} does. */
    public abstract static class Lazy {
        private volatile Object value;

        protected abstract Object make();

        public Object get() {
            Object v = value;
            if (v == null) {
                synchronized (this) {
                    v = value;
                    if (v == null) {
                        v = value = make();
                    }
                }
            }
            return v;
        }
    }

    public static class Given extends Lazy {
        private final Supplier<Object> made;

        public Given(Supplier<Object> made) {
            this.made = made;
        }

        @Override
        protected Object make() {
            return made.get();
        }
    }

    /** What a class gets by an interface: its methods are the interface's own. */
    public interface Keeps {
        Slot kept();

        default void keep(Object o) {
            kept().held = o;
        }

        default Object give() {
            return kept().held;
        }
    }

    public static class Slot {
        private static volatile Object shared;
        protected volatile Object held;

        public static void share(Object o) {
            shared = o;
        }

        public static Object shared() {
            return shared;
        }

        public void put(Object o) {
            held = o;
        }

        public Object take() {
            return held;
        }
    }

    /** Runs what it is given, and lets other threads have what that made. */
    public static class Registry {
        private final Map<Object, Object> made = new HashMap<>();
        private final AtomicReference<Object> latest = new AtomicReference<>();
        private volatile Object[] all = {};
        private volatile boolean done;

        public synchronized Object computeIfAbsent(Object key, Function<Object, Object> how) {
            Object v = made.get(key);
            if (v == null) {
                made.put(key, v = how.apply(key));
            }
            return v;
        }

        public synchronized Object get(Object key) {
            return made.get(key);
        }

        public Object updateAndGet(UnaryOperator<Object> how) {
            for (; ; ) {
                Object old = latest.get();
                Object v = how.apply(old);
                if (latest.compareAndSet(old, v)) {
                    return v;
                }
            }
        }

        public Object latest() {
            return latest.get();
        }

        public void addAll(List<Object> given) {
            Object[] more = new Object[given.size()];
            for (int i = 0; i < more.length; i++) {
                more[i] = given.get(i);
            }
            all = more;
        }

        public void replaceAll(UnaryOperator<Object> how) {
            Object[] more = all.clone();
            for (int i = 0; i < more.length; i++) {
                more[i] = how.apply(more[i]);
            }
            all = more;
        }

        public Object first() {
            Object[] now = all;
            return now.length == 0 ? null : now[0];
        }

        public void run(Runnable task) {
            task.run();
            done = true;
        }

        public boolean isDone() {
            return done;
        }

        public Object call(Callable<Object> task) throws Exception {
            Object v = task.call();
            latest.set(v);
            return v;
        }
    }

    /** Left to who uses it: it is for one thread, or a lock. */
    public static class Plain {
        protected Object held;

        public void put(Object o) {
            held = o;
        }

        public Object take() {
            return held;
        }
    }

    public static class Program {
        /** Says nothing of its own: each call is by its type. */
        static class Mine extends Slot implements Keeps {
            @Override
            public Slot kept() {
                return this;
            }

            void putOwn(Object o) {
                put(o);
            }

            Object takeOwn() {
                return take();
            }

            void putSuper(Object o) {
                super.put(o);
            }

            Object takeSuper() {
                return super.take();
            }
        }

        static class Below extends Mine {}

        /** Its own methods, that go on to the library's. */
        static class Through extends Slot {
            @Override
            public void put(Object o) {
                super.put(o);
            }

            @Override
            public Object take() {
                return super.take();
            }
        }

        /** Its own methods alone, on a field that isn't volatile: a race, which stays one. */
        static class Racy extends Slot {
            private Object own;

            @Override
            public void put(Object o) {
                own = o;
            }

            @Override
            public Object take() {
                return own;
            }
        }

        /** Overrides what its own superclass, by whose type it is called, has from the library. */
        static class RacyBelow extends Mine {
            private Object own;

            @Override
            public void put(Object o) {
                own = o;
            }

            @Override
            public Object take() {
                return own;
            }
        }

        /** The program's own interface, that extends the library's. */
        interface KeepsMore extends Keeps {}

        static class MineByInterface extends Slot implements KeepsMore {
            @Override
            public Slot kept() {
                return this;
            }

            void keepSuper(Object o) {
                KeepsMore.super.keep(o);
            }
        }

        static class MyMap extends ConcurrentHashMap<String, Object> {}

        static class MinePlain extends Plain {
            synchronized void putLocked(Object o) {
                put(o);
            }

            synchronized Object takeLocked() {
                return super.take();
            }
        }

        static class Lazily extends Lazy {
            @Override
            protected Object make() {
                return new int[] {1};
            }
        }

        /** What the taker finds in the array: 1, or "none" if it came first; 0, from before the store, only by a race. */
        private static String handedOver(Consumer<Object> put, Supplier<Object> take) throws InterruptedException {
            String[] found = new String[1];
            Thread puts = new Thread(() -> put.accept(new int[] {1}));
            Thread takes = new Thread(() -> {
                int[] a = (int[]) take.get();
                found[0] = a == null ? "none" : "" + a[0];
            });
            puts.start();
            takes.start();
            puts.join();
            takes.join();
            return found[0];
        }

        /** Two threads hand an array over, by one way to write the calls. */
        public static String by(String way) throws InterruptedException {
            Mine mine = new Mine();
            Below below = new Below();
            Through through = new Through();
            Racy racy = new Racy();
            Slot racyByTheLibrarysType = racy;
            Mine racyByItsSuperclass = new RacyBelow();
            MineByInterface byInterface = new MineByInterface();
            KeepsMore keeps = byInterface;
            Keeps aLambda = () -> mine;
            KeepsMore aLambdaBelow = () -> mine;
            KeepsMore anonymous = new KeepsMore() {
                @Override
                public Slot kept() {
                    return mine;
                }
            };
            MyMap map = new MyMap();
            Slot theLibrarys = new Slot();
            MinePlain plain = new MinePlain();
            return switch (way) {
                case "itsOwnType" -> handedOver(o -> mine.put(o), () -> mine.take());
                case "fromInside" -> handedOver(o -> mine.putOwn(o), () -> mine.takeOwn());
                case "super" -> handedOver(o -> mine.putSuper(o), () -> mine.takeSuper());
                case "twoLevelsDown" -> handedOver(o -> below.put(o), () -> below.take());
                case "methodReference" -> handedOver(mine::put, mine::take);
                case "unboundReference" -> {
                    Function<Mine, Object> take = Mine::take;
                    BiConsumer<Mine, Object> put = Mine::put;
                    yield handedOver(o -> put.accept(mine, o), () -> take.apply(mine));
                }
                case "interfacesDefault" -> handedOver(o -> mine.keep(o), () -> mine.give());
                case "static" -> handedOver(o -> Mine.share(o), () -> Mine.shared());
                case "staticReference" -> handedOver(Mine::share, Mine::shared);
                case "itsField" -> handedOver(o -> mine.held = o, () -> mine.held);
                case "fieldThenMethod" -> handedOver(o -> mine.held = o, () -> mine.take());
                case "methodThenField" -> handedOver(o -> mine.put(o), () -> mine.held);
                case "overrideThatGoesOn" -> handedOver(o -> through.put(o), () -> through.take());
                case "racyOverride" -> handedOver(o -> racy.put(o), () -> racy.take());
                case "racyOverrideByTheLibrarysType" -> handedOver(
                        o -> racyByTheLibrarysType.put(o), () -> racyByTheLibrarysType.take());
                case "racyOverrideByItsSuperclass" -> handedOver(
                        o -> racyByItsSuperclass.put(o), () -> racyByItsSuperclass.take());
                case "interfaceBelow" -> handedOver(o -> keeps.keep(o), () -> keeps.give());
                case "interfacesSuper" -> handedOver(o -> byInterface.keepSuper(o), () -> byInterface.give());
                case "interfacesDefaultOfALambda" -> handedOver(o -> aLambda.keep(o), () -> aLambda.give());
                case "interfacesDefaultOfALambdaBelow" -> handedOver(
                        o -> aLambdaBelow.keep(o), () -> aLambdaBelow.give());
                case "interfacesDefaultOfAnAnonymousClass" -> handedOver(
                        o -> anonymous.keep(o), () -> anonymous.give());
                case "referenceToALambdasDefault" -> handedOver(aLambdaBelow::keep, aLambdaBelow::give);
                case "librarysReference" -> handedOver(theLibrarys::put, theLibrarys::take);
                case "librarysField" -> handedOver(o -> theLibrarys.held = o, () -> theLibrarys.held);
                case "jdksReference" -> {
                    BiConsumer<String, Object> put = map::put;
                    Function<String, Object> take = map::get;
                    yield handedOver(o -> put.accept("a", o), () -> take.apply("a"));
                }
                case "locked" -> handedOver(o -> plain.putLocked(o), () -> plain.takeLocked());
                default -> throw new IllegalArgumentException(way);
            };
        }

        /** Its element is made as it is asked for. */
        static class Making extends AbstractList<Object> {
            @Override
            public Object get(int i) {
                return new int[] {1};
            }

            @Override
            public int size() {
                return 1;
            }
        }

        /** As {@link #by}, where the library runs what makes the array; {@code locked}: each thread holds a lock meanwhile. */
        public static String madeBy(String way, boolean locked) throws InterruptedException {
            Registry r = new Registry();
            int[][] left = new int[1][];
            Consumer<Object> put =
                    switch (way) {
                        case "computeIfAbsent" -> o -> r.computeIfAbsent("k", k -> new int[] {1});
                        case "updateAndGet" -> o -> r.updateAndGet(k -> new int[] {1});
                        case "addAll" -> o -> r.addAll(new Making());
                        case "replaceAll" -> {
                            r.addAll(List.of(new int[] {1}));
                            yield o -> r.replaceAll(k -> new int[] {1});
                        }
                        case "run" -> o -> r.run(() -> left[0] = new int[] {1});
                        case "call" -> o -> {
                            try {
                                r.call(() -> new int[] {1});
                            } catch (Exception e) {
                                throw new IllegalStateException(e);
                            }
                        };
                        default -> throw new IllegalArgumentException(way);
                    };
            Supplier<Object> take =
                    switch (way) {
                        case "computeIfAbsent" -> () -> r.get("k");
                        case "run" -> () -> r.isDone() ? left[0] : null;
                        case "addAll", "replaceAll" -> () -> r.first();
                        default -> () -> r.latest();
                    };
            if (!locked) {
                return handedOver(put, take);
            }
            Object lock = new Object();
            return handedOver(
                    o -> {
                        synchronized (lock) {
                            put.accept(o);
                        }
                    },
                    () -> {
                        synchronized (lock) {
                            return take.get();
                        }
                    });
        }

        public static String madeByAnOverride() throws InterruptedException {
            return madeOnce(new Lazily());
        }

        public static String madeByAFunction() throws InterruptedException {
            return madeOnce(new Given(() -> new int[] {1}));
        }

        private static String madeOnce(Lazy lazy) throws InterruptedException {
            int[] found = new int[2];
            Thread a = new Thread(() -> found[0] = ((int[]) lazy.get())[0]);
            Thread b = new Thread(() -> found[1] = ((int[]) lazy.get())[0]);
            a.start();
            b.start();
            a.join();
            b.join();
            return found[0] + " " + found[1];
        }
    }
}
