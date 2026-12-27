/** Prints what a real JVM prints: the interpreter is held against that. */
public class Arithmetic {
    static int seed = 12345;

    static int next() {
        seed = seed * 1103515245 + 12345;
        return seed;
    }

    static int down(int n) {
        return n == 0 ? 0 : n + down(n - 1);
    }

    public static void main(String[] args) {
        int min = 1 << 31;
        System.out.println(min / -1 + " " + min % -1 + " " + -min + " " + (min - 1));
        System.out.println(-7 / 2 + " " + -7 % 2 + " " + (-7 >> 1) + " " + (-7 >>> 28) + " " + (1 << 33));
        int h = 0;
        for (int i = 0; i < 200; i++) {
            int a = next(), b = next();
            h = h * 31 + (a + b ^ a * b) + (b == 0 ? 1 : a / b + a % b) + (a << b) + (a >> b) + (a >>> b) + (a & b | -a);
            if (a < b && a != 5 || a >= 1000) {
                h -= 3;
            }
        }
        System.out.println(h);
        System.out.println(down(100) + " " + (h > 0) + " " + null + " end");
    }
}
