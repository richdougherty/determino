package watched;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** Places of many kinds where a debugger evaluates expressions: each calls {@link #here}. */
public class Shop<G extends Comparable<G>> {
    private static int opened = 3;
    private final List<G> goods = new ArrayList<>();
    private final Map<String, Till> tills = new HashMap<>();
    private String name = "corner";
    Object anything = "text";
    String label = "of the shop";

    enum Kind {
        PLAIN, ODD {
            @Override
            int weight() {
                int own = 5;
                here();
                return own;
            }
        };

        private final int base = 2;

        int weight() {
            here();
            return base;
        }
    }

    record Price(int euros, int cents) {
        int all() {
            here();
            return euros * 100 + cents;
        }
    }

    sealed interface Offer permits Cheap {
        int SIZE = 9;

        int percent();

        default int twice() {
            int n = percent();
            here();
            return 2 * n;
        }
    }

    static final class Cheap implements Offer {
        private int off = 10;

        public int percent() {
            return off;
        }
    }

    static class Counted {
        private static int count = 1;
        private int secret = 77; int marks = 1;
        /** Java doesn't see it from the class below, where this is the shop's. */
        private String label = "of a counter";

        private int doubled(int n) {
            return 2 * n;
        }

        String kind() {
            return "counted";
        }
    }

    class Till extends Counted {
        private long money = 1L << 40; int marks = 2;
        private String name = "till";

        class Drawer {
            private byte coins = 7;

            void open(short by, double rate) {
                char c = 'x';
                here();
                coins += (byte) (by + name.length() * goods.size());
            }
        }

        <K extends Number> K takes(K amount, List<? super K> seen) {
            Function<K, String> shows = k -> {
                String text = k + "!";
                here();
                return text + name;
            };
            shows.apply(amount);
            return amount;
        }

        @Override
        String kind() {
            here();
            return "till of " + super.kind();
        }
    }

    static void here() {}

    Supplier<String> anonymous(int given) {
        int local = given + 1;
        return new Supplier<>() {
            private int inside = 6;

            @Override
            public String get() {
                String mine = "mine";
                here();
                return mine + local + inside + name;
            }
        };
    }

    int within(int by) {
        class Local {
            int times = 4;

            int go() {
                here();
                return times * by + goods.size();
            }
        }
        return new Local().go();
    }

    static <T extends Comparable<T>> T most(List<T> all) {
        T best = all.get(0);
        for (T one : all) {
            here();
            if (one.compareTo(best) > 0) {
                best = one;
            }
        }
        return best;
    }

    Shop(G first) {
        here();
        goods.add(first);
    }

    public static void main(String[] args) {
        Shop<String> shop = new Shop<>("apple");
        shop.goods.add("pear");
        Shop<String>.Till till = shop.new Till();
        shop.tills.put("a", till);
        Object hidden = List.of(1, 2, 3);
        till.new Drawer().open((short) 2, 0.5);
        till.takes(12, new ArrayList<Number>());
        till.kind();
        shop.anonymous(8).get();
        shop.within(3);
        most(List.of(4, 9));
        Kind.PLAIN.weight();
        Kind.ODD.weight();
        new Price(3, 50).all();
        new Cheap().twice();
        here();
    }
}
