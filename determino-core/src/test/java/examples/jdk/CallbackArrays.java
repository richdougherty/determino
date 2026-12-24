package examples.jdk;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Arrays that the program's methods write and give the JDK's code that called them. */
public final class CallbackArrays {
    private CallbackArrays() {}

    /** A collection of the program's own, as Undertow's header values are. */
    private static final class Two extends AbstractCollection<String> {
        @Override
        public Iterator<String> iterator() {
            return List.of("a", "b").iterator();
        }

        @Override
        public int size() {
            return 2;
        }

        @Override
        public Object[] toArray() {
            Object[] array = new Object[2];
            array[0] = "a";
            array[1] = "b";
            return array;
        }
    }

    public static String returned() {
        return new ArrayList<>(new Two()) + " " + List.copyOf(new Two());
    }

    /** By a lambda. */
    public static String mapped() {
        return Stream.of(1)
                .flatMap(i -> {
                    Object[] array = new Object[1];
                    array[0] = "c";
                    return Stream.of(array);
                })
                .toList()
                .toString();
    }

    /** One the JDK's code gives, to fill. */
    public static String filled() throws IOException {
        InputStream in = new InputStream() {
            private boolean read;

            @Override
            public int read() {
                return -1;
            }

            @Override
            public int read(byte[] bytes, int off, int len) {
                if (read) {
                    return -1;
                }
                read = true;
                bytes[off] = 'd';
                bytes[off + 1] = 'e';
                return 2;
            }
        };
        return new BufferedReader(new InputStreamReader(in)).readLine();
    }

    private static int[] shared;

    /** One that the JDK's code has had since before the call, and the lambda reaches by a field: not in its descriptor. */
    public static String throughAField() {
        shared = new int[] {1, 0, 0};
        return Arrays.stream(shared)
                .peek(v -> {
                    if (v < 3) {
                        shared[v] = v + 1;
                    }
                })
                .boxed()
                .toList()
                .toString();
    }

    /** By a class of the program's that a test may leave outside: {@link Adder}. */
    public static int added() {
        return new Adder().sum(() -> {
            int[] array = new int[2];
            array[0] = 1;
            array[1] = 2;
            return array;
        });
    }

    /** Calls the program back for an array, and reads it. */
    public static final class Adder {
        int sum(Supplier<int[]> source) {
            int sum = 0;
            for (int v : source.get()) {
                sum += v;
            }
            return sum;
        }
    }

    private static final class Next {
        private Next(int v) {
            if (v < 3) {
                shared[v] = v + 1;
            }
        }
    }

    /** As {@link #throughAField}, by a constructor: the method the JDK's code calls. */
    public static String byAConstructor() {
        shared = new int[] {1, 0, 0};
        long made = Arrays.stream(shared).mapToObj(Next::new).toList().size();
        return made + " " + Arrays.toString(shared);
    }

    /** A method that is given an array, called by the program: its store may still wait after it returns. */
    public static String storeThenLoad() throws InterruptedException {
        int[] x = new int[1];
        int[] y = new int[1];
        int[] seen = new int[2];
        Thread a = new Thread(() -> {
            set(x);
            seen[0] = y[0];
        });
        Thread b = new Thread(() -> {
            set(y);
            seen[1] = x[0];
        });
        a.start();
        b.start();
        a.join();
        b.join();
        return seen[0] + " " + seen[1];
    }

    private static int[] set(int[] array) {
        array[0] = 1;
        return array;
    }
}
