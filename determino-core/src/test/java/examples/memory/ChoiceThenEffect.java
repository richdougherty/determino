package examples.memory;

import java.io.IOException;
import java.io.InputStream;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A thread whose step may go one of two ways (which write it reads, whether a weak compare-and-set fails), and which on one
 * of them does something that another thread does too and that is told by no step: who takes the next thread number, or seed.
 */
public final class ChoiceThenEffect {
    private ChoiceThenEffect() {}

    static int x, y;
    static final AtomicInteger FLAG = new AtomicInteger();

    /** What the reader does and what the other thread does. */
    record Effects(Asked mine, Asked other, Asked after) {
        static Effects of(Asked mine, Asked other) {
            return new Effects(mine, other, () -> "");
        }

        static Effects same(Asked both) {
            return of(both, both);
        }
    }

    interface Asked {
        Object get();
    }

    private static Effects effects(String what) throws Exception {
        Thread t = new Thread(() -> {}, "t");
        return switch (what) {
            case "thread name" -> Effects.same(() -> new Thread(() -> {}).getName());
            case "thread id" -> Effects.same(() -> new Thread(() -> {}, "z").threadId());
            case "thread started" -> Effects.same(() -> {
                Thread s = new Thread(() -> {}, "s");
                s.start();
                return s.threadId();
            });
            case "hash" -> Effects.same(() -> new Object().hashCode());
            case "text" -> Effects.same(() -> new Object().toString());
            case "random" -> Effects.same(() -> new Random().nextInt());
            case "uuid" -> Effects.same(() -> UUID.randomUUID().toString());
            case "math" -> Effects.same(Math::random);
            case "group" -> {
                ThreadGroup g = new ThreadGroup("g");
                yield Effects.of(() -> {
                    g.setMaxPriority(3);
                    return "";
                }, g::getMaxPriority);
            }
            case "set daemon" -> Effects.of(() -> daemon(t), t::isDaemon);
            case "is daemon" -> Effects.of(t::isDaemon, () -> daemon(t));
            case "set name" -> Effects.of(() -> {
                t.setName("u");
                return "";
            }, t::getName);
            case "loads" -> loads();
            default -> throw new IllegalArgumentException(what);
        };
    }

    private static Object daemon(Thread t) {
        t.setDaemon(true);
        return "";
    }

    /** Each uses a class that the JVM asks the program's loader for, which writes down in which order it was asked. */
    private static Effects loads() throws ReflectiveOperationException {
        Loader loader = new Loader();
        Runnable one = loader.user("UsesOne"), two = loader.user("UsesTwo");
        loader.asked = "";
        return new Effects(() -> {
            one.run();
            return "";
        }, () -> {
            two.run();
            return "";
        }, () -> loader.asked);
    }

    public static class One {}

    public static class Two {}

    public static class UsesOne implements Runnable {
        @Override
        public void run() {
            new One();
        }
    }

    public static class UsesTwo implements Runnable {
        @Override
        public void run() {
            new Two();
        }
    }

    private static final class Loader extends ClassLoader {
        private static final String OURS = ChoiceThenEffect.class.getName() + "$";

        volatile String asked = "";

        Loader() {
            super(ChoiceThenEffect.class.getClassLoader());
        }

        Runnable user(String name) throws ReflectiveOperationException {
            return (Runnable) loadClass(OURS + name).getConstructor().newInstance();
        }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(OURS + "Uses") && !name.equals(OURS + "One") && !name.equals(OURS + "Two")) {
                return super.loadClass(name, resolve);
            }
            Class<?> c = findLoadedClass(name);
            if (c != null) {
                return c;
            }
            if (!name.startsWith(OURS + "Uses")) {
                asked += name.substring(OURS.length()) + " ";
            }
            try (InputStream in = ChoiceThenEffect.class.getResourceAsStream(
                    name.substring(name.lastIndexOf('.') + 1) + ".class")) {
                byte[] bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    /** Whether the step went the rare way. */
    private static boolean rare(String choice) {
        return switch (choice) {
            case "stale read" -> {
                int first = y;
                yield first == 1 && x == 0;
            }
            case "weak failure" -> !FLAG.weakCompareAndSetPlain(0, 0);
            default -> throw new IllegalArgumentException(choice);
        };
    }

    /** {@code both}: whether the other thread's effect hangs on a choice too. */
    public static String run(String choice, String effect, boolean both) throws Exception {
        x = 0;
        y = 0;
        Effects e = effects(effect);
        Object[] got = {"-", "-"};
        Thread reader = new Thread(() -> {
            if (rare(choice)) {
                got[0] = e.mine().get();
            }
        }, "reader");
        Thread other = new Thread(() -> {
            if (!both || rare(choice)) {
                got[1] = e.other().get();
            }
        }, "other");
        reader.start();
        other.start();
        x = 1;
        y = 1;
        reader.join();
        other.join();
        return got[0] + " " + got[1] + " " + e.after().get();
    }
}
