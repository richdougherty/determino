package examples;

/** A class that calls many methods of another: {@code ProgramRewritesOnceTest} counts how often the callee is read. */
public class ManyCalls {
    public static class Callee {
        static int a(int x) { return x + 1; }
        static int b(int x) { return x + 2; }
        static int c(int x) { return x + 3; }
        static int d(int x) { return x + 4; }
        static int e(int x) { return x + 5; }
        static int f(int x) { return x + 6; }
        static int g(int x) { return x + 7; }
        static int h(int x) { return x + 8; }
    }

    public static int all(int x) {
        return Callee.a(x) + Callee.b(x) + Callee.c(x) + Callee.d(x) + Callee.e(x) + Callee.f(x) + Callee.g(x) + Callee.h(x);
    }
}
