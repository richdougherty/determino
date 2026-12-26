/** For measuring: sums over an array and a field, with calls and branches. */
public class Loop {
    int sum;

    int mixed(int v) {
        return v < 3000 ? v + sum : v + 1;
    }

    public static void main(String[] args) {
        Loop l = new Loop();
        int[] a = new int[1000];
        for (int i = 0; i < a.length; i++) {
            a[i] = i * 7;
        }
        for (int round = 0; round < 2000; round++) {
            for (int i = 0; i < a.length; i++) {
                l.sum = l.sum + l.mixed(a[i]);
            }
        }
        System.out.println(l.sum);
    }
}
