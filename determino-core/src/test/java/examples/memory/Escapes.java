package examples.memory;

import java.util.ArrayList;
import java.util.List;

/** Constructors that let {@code this} out before they are done, and two that don't. */
public class Escapes {
    public static class Keeps {
        final List<Object> list = new ArrayList<>();
        final int[] cells = {1, 2, 3};
        final long sum;
        int count;

        Keeps(int n) {
            count++;
            list.add(n);
            sum = n > 0 ? count + (long) cells[0] : 0;
        }

        Keeps() {
            this(3);
        }
    }

    public static class KeepsToo extends Keeps {
        final Object more = new Object();
    }

    public static class Stores {
        static Object last;
        final int i;

        Stores() {
            last = this;
            i = 1;
        }
    }

    public static class StoresLater extends Stores {
        final int j = 2;
    }

    public static class Calls {
        final int i;

        Calls() {
            hello();
            i = 1;
        }

        void hello() {}
    }

    public static class Captures {
        final Runnable r;
        final int i;

        Captures() {
            r = () -> System.out.println(this);
            i = 1;
        }
    }

    public static class Arrays {
        final int i;

        Arrays(Object[] a) {
            Arrays me = this;
            a[0] = me;
            i = 1;
        }
    }

    public static class Links {
        final Links next;
        final int i;

        Links(Links other) {
            next = other == null ? this : other;
            i = 1;
        }
    }
}
