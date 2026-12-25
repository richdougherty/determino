package rules;

import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** A store, a call of the JDK's that is given an object, and a store: may another thread see the second and not the first? */
public class CallBetweenStores {
    static final class Port {
        int number;
    }

    interface Call {
        Object on(State s);
    }

    static final class State {
        int x;
        boolean ready;
        final Port port = new Port();
        final Integer box = 1000;
        final String text = "abc";
        Object got;
        String seen;
        Port current;
    }

    private static String run(Call call) throws InterruptedException {
        State s = new State();
        Thread writer = new Thread(() -> {
            s.x = 1;
            s.got = call.on(s);
            s.ready = true;
        });
        Thread reader = new Thread(() -> {
            boolean ready = s.ready;
            VarHandle.acquireFence();
            s.seen = ready + " " + s.x;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return s.seen;
    }

    public static String noCall() throws InterruptedException {
        return run(s -> s.port);
    }

    public static String requireNonNull() throws InterruptedException {
        return run(s -> Objects.requireNonNull(s.port));
    }

    public static String requireNonNullWithAMessage() throws InterruptedException {
        return run(s -> Objects.requireNonNull(s.port, "port"));
    }

    public static String requireNonNullElse() throws InterruptedException {
        return run(s -> Objects.requireNonNullElse(s.port, "none"));
    }

    public static String isNull() throws InterruptedException {
        return run(s -> Objects.isNull(s.port) ? s.box : s.text);
    }

    public static String nonNull() throws InterruptedException {
        return run(s -> Objects.nonNull(s.port) ? s.box : s.text);
    }

    public static String objectsEquals() throws InterruptedException {
        return run(s -> Objects.equals(s.port, s.box) ? s.box : s.text);
    }

    public static String objectsHashCode() throws InterruptedException {
        return run(s -> Objects.hashCode(s.box) == 1 ? s.box : s.text);
    }

    public static String integerEquals() throws InterruptedException {
        return run(s -> s.box.equals(s.port) ? s.box : s.text);
    }

    public static String stringEquals() throws InterruptedException {
        return run(s -> s.text.equals(s.port) ? s.box : s.text);
    }

    public static String listOf() throws InterruptedException {
        return run(s -> List.of(s.port, s.port));
    }

    public static String optionalOf() throws InterruptedException {
        return run(s -> Optional.of(s.port));
    }

    /** One thread alone: a list's equals reads the array it is a view of, where the store before has to be. */
    public static String equalViews() {
        Integer[] left = {1, 2}, right = {1, 3};
        List<Integer> a = Arrays.asList(left), b = Arrays.asList(right);
        right[1] = 2;
        boolean equal = Objects.equals(a, b);
        left[0] = 7;
        return equal + " " + (Objects.hashCode(a) == Objects.hashCode(b));
    }

    /** An object published through the call: its field may still be 0 to who finds it. */
    public static String published() throws InterruptedException {
        State s = new State();
        Thread writer = new Thread(() -> {
            Port p = s.port;
            p.number = 8080;
            s.current = Objects.requireNonNull(p);
        });
        Thread reader = new Thread(() -> {
            Port p = s.current;
            s.seen = p == null ? "none" : "" + p.number;
        });
        writer.start();
        reader.start();
        writer.join();
        reader.join();
        return s.seen;
    }
}
