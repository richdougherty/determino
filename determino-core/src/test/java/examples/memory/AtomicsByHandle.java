package examples.memory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.function.IntUnaryOperator;

/** Atomics whose methods are called through a method handle or {@code Method.invoke}. */
public class AtomicsByHandle {
    private interface Read {
        int of() throws Throwable;
    }

    private interface Write {
        void of() throws Throwable;
    }

    volatile int field;

    /**
     * Something that starts at 0: ways to write 1 to it and to read it, by name. The other thread always does so by the direct
     * call: two calls by handles were ordered before, as any two of the JDK's that may synchronise.
     */
    private static final class Flag {
        final AtomicInteger a = new AtomicInteger();
        final AtomicIntegerArray array = new AtomicIntegerArray(1);
        final AtomicsByHandle o = new AtomicsByHandle();
        final AtomicIntegerFieldUpdater<AtomicsByHandle> updater =
                AtomicIntegerFieldUpdater.newUpdater(AtomicsByHandle.class, "field");

        Write write(String how) throws ReflectiveOperationException {
            return switch (how) {
                case "handle" -> {
                    MethodHandle set = MethodHandles.lookup()
                            .findVirtual(AtomicInteger.class, "set", MethodType.methodType(void.class, int.class));
                    yield () -> {
                        set.invokeExact(a, 1);
                    };
                }
                case "reflection" -> {
                    Method cas = AtomicInteger.class.getMethod("compareAndSet", int.class, int.class);
                    yield () -> cas.invoke(a, 0, 1);
                }
                case "array" -> {
                    Method set = AtomicIntegerArray.class.getMethod("getAndSet", int.class, int.class);
                    yield () -> set.invoke(array, 0, 1);
                }
                case "updater" -> {
                    Method set = AtomicIntegerFieldUpdater.class.getMethod("set", Object.class, int.class);
                    yield () -> set.invoke(updater, o, 1);
                }
                case "function" -> {
                    Method update = AtomicInteger.class.getMethod("updateAndGet", IntUnaryOperator.class);
                    yield () -> update.invoke(a, (IntUnaryOperator) x -> x + 1);
                }
                default -> throw new IllegalArgumentException(how);
            };
        }

        void setDirectly() {
            a.set(1);
            array.set(0, 1);
            updater.set(o, 1);
        }

        int getDirectly(String how) {
            return how.equals("array") ? array.get(0) : how.equals("updater") ? updater.get(o) : a.get();
        }

        Read read(String how) throws ReflectiveOperationException {
            return switch (how) {
                case "handle" -> {
                    MethodHandle get = MethodHandles.lookup()
                            .findVirtual(AtomicInteger.class, "get", MethodType.methodType(int.class));
                    yield () -> (int) get.invokeExact(a);
                }
                case "reflection" -> {
                    Method get = AtomicInteger.class.getMethod("getAcquire");
                    yield () -> (Integer) get.invoke(a);
                }
                case "array" -> {
                    Method get = AtomicIntegerArray.class.getMethod("get", int.class);
                    yield () -> (Integer) get.invoke(array, 0);
                }
                case "updater" -> {
                    MethodHandle get = MethodHandles.lookup()
                            .findVirtual(
                                    AtomicIntegerFieldUpdater.class,
                                    "get",
                                    MethodType.methodType(int.class, Object.class));
                    yield () -> (int) get.invoke(updater, o);
                }
                case "function" -> {
                    Method text = Object.class.getMethod("toString");
                    yield () -> text.invoke(a).equals("1") ? 1 : 0;
                }
                default -> throw new IllegalArgumentException(how);
            };
        }
    }

    private static Thread start(Write body) {
        Thread t = new Thread(() -> {
            try {
                body.of();
            } catch (Throwable e) {
                throw new AssertionError(e);
            }
        });
        t.start();
        return t;
    }

    /** A list filled by one thread, and used by another once told, the one or the other {@code how}: "[7]", or "-" if not told yet. */
    public static String listHandedOver(String how, boolean writes) throws Throwable {
        Flag flag = new Flag();
        Write write = writes ? flag.write(how) : flag::setDirectly;
        Read read = writes ? () -> flag.getDirectly(how) : flag.read(how);
        List<Integer> list = new ArrayList<>();
        Thread t = start(() -> {
            list.add(7);
            write.of();
        });
        String seen = read.of() == 1 ? list.toString() : "-";
        t.join();
        return seen;
    }

    private int data;

    /** What the reader finds, then in a plain field written before it. */
    public static String message(String how, boolean writes) throws Throwable {
        Flag flag = new Flag();
        Write write = writes ? flag.write(how) : flag::setDirectly;
        Read read = writes ? () -> flag.getDirectly(how) : flag.read(how);
        AtomicsByHandle o = new AtomicsByHandle();
        Thread t = start(() -> {
            o.data = 1;
            write.of();
        });
        int told = read.of(), found = o.data;
        t.join();
        return told + " " + found;
    }

    private static class Counter extends AtomicInteger {
        @Override
        public int intValue() {
            return 40 + super.intValue();
        }
    }

    private static String result(Read call) {
        try {
            return "" + call.of();
        } catch (InvocationTargetException e) {
            return "in it, " + e.getCause();
        } catch (Throwable e) {
            return e.toString();
        }
    }

    /** What calls of all sorts give, the ones that the JVM refuses too. */
    public static String results() throws Throwable {
        AtomicInteger a = new AtomicInteger(3);
        Counter counter = new Counter();
        Method get = AtomicInteger.class.getMethod("get"), set = AtomicInteger.class.getMethod("set", int.class);
        Method value = Number.class.getMethod("intValue");
        Method update = AtomicInteger.class.getMethod("updateAndGet", IntUnaryOperator.class);
        Method element = AtomicIntegerArray.class.getMethod("get", int.class);
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        MethodHandle got = lookup.findVirtual(AtomicInteger.class, "get", MethodType.methodType(int.class));
        MethodHandle valued = lookup.findVirtual(AtomicInteger.class, "intValue", MethodType.methodType(int.class));
        IntUnaryOperator throwing = x -> {
            throw new IllegalStateException("the program's");
        };
        return String.join(
                "\n",
                result(() -> (Integer) get.invoke(a)),
                result(() -> {
                    set.invoke(a, (short) 5); // Widened.
                    return a.get();
                }),
                result(() -> (Integer) set.invoke(a, 5L)),
                result(() -> (Integer) set.invoke(a)),
                result(() -> (Integer) get.invoke("a string")),
                result(() -> (Integer) get.invoke(null)),
                result(() -> (Integer) get.invoke(counter)),
                result(() -> (Integer) value.invoke(counter)),
                result(() -> (Integer) value.invoke(9)),
                result(() -> (Integer) update.invoke(a, throwing)),
                result(() -> (Integer) element.invoke(new AtomicIntegerArray(1), 4)),
                result(() -> (int) got.invokeExact(a)),
                result(() -> (int) got.invokeExact((AtomicInteger) null)),
                result(() -> (int) valued.invokeExact((AtomicInteger) counter)),
                result(() -> (int) got.bindTo(a).invokeExact()),
                lookup.revealDirect(got).toString());
    }
}
