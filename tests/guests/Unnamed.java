/** Compiled without the names of its variables: what its parameters have while it runs. */
public class Unnamed {
    final int seen;

    Unnamed(int first) {
        seen = first;
    }

    long sum(long wide, String text, double d, char c, int[] many, boolean yes) {
        long all = wide + text.length() + (long) d + c + many.length + seen;
        Thread.onSpinWait();
        return yes ? all : -all;
    }

    static int twice(int n) {
        n += n;
        Thread.onSpinWait();
        return n;
    }

    public static void main(String[] args) {
        System.out.println(new Unnamed(5).sum(1L << 40, "four", 2.5, 'x', new int[3], true) + twice(21));
    }
}
