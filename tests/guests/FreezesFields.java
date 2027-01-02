/** An object with a field that is final and one that isn't, left for another thread by a plain store. */
public class FreezesFields {
    static class Pair {
        final int one;
        int two;

        Pair(int one, int two) {
            this.one = one;
            this.two = two;
        }
    }

    static Pair pair;

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(() -> {
            Pair p = new Pair(7, 7);
            // Has final fields of its own.
            String other = new String(new char[] {'a'});
            pair = p;
        });
        Thread b = new Thread(() -> {
            Pair p = pair;
            System.out.println(p == null ? "none" : p.one + "," + p.two);
        });
        a.start();
        b.start();
        a.join();
        b.join();
    }
}
