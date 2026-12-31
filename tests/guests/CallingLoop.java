/** A loop that calls a static, a virtual and an interface's method, a constructor's aside. */
public class CallingLoop implements java.util.function.IntUnaryOperator {
    int by = 3;

    static int twice(int n) {
        return n * 2;
    }

    long plus(long n) {
        return n + by;
    }

    @Override
    public int applyAsInt(int n) {
        return n ^ by;
    }

    public static void main(String[] args) {
        CallingLoop own = new CallingLoop();
        java.util.function.IntUnaryOperator other = own;
        long sum = 0;
        for (int i = 0; i < 2000; i++) {
            sum = own.plus(sum) + twice(i) + other.applyAsInt(i);
        }
        System.out.println(sum);
    }
}
