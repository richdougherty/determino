// Methods that call themselves. In which of them OpenJ9's compiler makes a loop of that is in tests/openj9.rs.
public class Again {
    static int g;
    Again next;
    int f;

    static class Below extends Again { int over(int n) { return n == 0 ? 9 : super.over(n); } }

    static int fact(int n) { if (n <= 1) return 1; return n * fact(n - 1); }
    static int fib(int n) { if (n < 2) return n; return fib(n - 1) + fib(n - 2); }
    static int even(int n) { if (n == 0) return 1; return odd(n - 1); }
    static int odd(int n) { if (n == 0) return 0; return even(n - 1); }
    static int tail(int n, int a) { if (n == 0) return a; return tail(n - 1, a + n); }
    static long wide(long a, int n, double d) { if (n == 0) return a + (long) d; return wide(a + n, n - 1, d + 1); }
    static void swap(int n, int a, int b) { if (n != 0) swap(n - 1, b, a); else g = a - b; }
    static int arms(int n) { if (n == 0) return g; if ((n & 1) == 0) return arms(n - 1); g += n; return arms(n - 1); }
    static int looped(int n) { if (n == 0) return g; for (int i = 0; i < n; i++) if (g == i) return i; return looped(n - 1); }
    int walk() { if (next == null) return f; return next.walk(); }
    int other(Again o, int n) { if (n == 0) return f; return o.other(this, n - 1); }
    final int last(int n) { if (n == 0) return f; f = n; return last(n - 1); }
    static Object nothing(int n) { if (n == 0) return null; return nothing(n - 1); }
    static int depth(int n) { if (n == 0) return new Throwable().getStackTrace().length; return depth(n - 1); }

    static boolean is(int n) { if (n == 0) return g == 0; return is(n - 1); }
    static byte small(int n) { if (n == 0) return (byte) g; return small(n - 1); }
    static int stored(int n) { if (n == 0) return g; int r = stored(n - 1); return r; }
    static int either(int n) { return n == 0 ? g : either(n - 1); }
    int over(int n) { if (n == 0) return f; return over(n - 1); }
    static int right(int n) { if (n == 0) return 0; return right(n - 1) + n; }
    static synchronized int locked(int n) { if (n == 0) return g; return locked(n - 1); }
    static int handles(int n) { try { g = 0; } catch (RuntimeException e) { g = 1; } if (n == 0) return g; return handles(n - 1); }
    static int sum(int n) { if (n == 0) return 0; return n + sum(n - 1); }

    static int a(int n) { return n <= 0 ? 1 : b(n - 1) + c(n - 2) + d(n - 3); }
    static int b(int n) { return n <= 0 ? 1 : a(n - 1) + c(n - 2) + d(n - 3); }
    static int c(int n) { return n <= 0 ? 1 : a(n - 1) + b(n - 2) + d(n - 3); }
    static int d(int n) { return n <= 0 ? 1 : a(n - 1) + b(n - 2) + c(n - 3); }

    static String throwsAtTheEnd(Again a) {
        try { return "" + a.other(null, 2); } catch (NullPointerException e) { return "null"; }
    }

    static void round() {
        g = 7;
        Again a = new Again(), b = new Again();
        a.next = b; b.next = new Below(); b.next.f = 3; a.f = 1; b.f = 2;
        System.out.print(fact(6) + " " + fib(7) + " " + even(7) + " " + tail(9, 0) + " " + wide(1L << 40, 5, 0.5) + " ");
        swap(3, 5, 9);
        System.out.print(g + " " + arms(5) + " " + looped(6) + " " + a.walk() + " " + a.other(b, 5) + " " + a.last(4) + " ");
        System.out.print(nothing(3) + " " + is(2) + " " + small(300) + " " + stored(3) + " " + either(4) + " " + a.over(3) + " ");
        System.out.println(b.next.over(3) + " " + right(5) + " " + locked(3) + " " + handles(2) + " " + a(6) + " " + sum(5) + " " + throwsAtTheEnd(a));
    }

    public static void main(String[] args) {
        depth(1);
        round();
        round();
        System.out.println(depth(5));
    }
}
