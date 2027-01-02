/** Loops of which C2 counts the turns, and some of which it doesn't, by what their test looks at. */
public class CountedLoops {
    static int limit;
    static volatile int now;
    int size;
    int[] all;
    int sum;

    CountedLoops(int size) {
        this.size = size;
        limit = size;
        now = size;
        all = new int[size];
        for (int i = 0; i < size; i++) {
            all[i] = 3 * i + 1;
        }
    }

    /** As over an ArrayList's own array. */
    static int field(CountedLoops c) {
        int sum = 0;
        for (int i = 0; i < c.size; i++) {
            sum += c.all[i];
        }
        return sum;
    }

    static int array(CountedLoops c) {
        int sum = 0;
        for (int i = 0; i < c.all.length; i++) {
            sum += c.all[i];
            c.sum = sum;
        }
        return sum;
    }

    static int statics(CountedLoops c) {
        int sum = 0;
        for (int i = 0; i < limit; i++) {
            sum += c.all[i];
        }
        return sum;
    }

    static int unequal(CountedLoops c) {
        int sum = 0;
        int n = c.size;
        for (int i = 0; i != n; i++) {
            sum += c.all[i];
        }
        for (int i = n; i != 0; i--) {
            sum += i;
        }
        return sum;
    }

    /** The test is of what the local was before the step. */
    static int before(CountedLoops c) {
        int sum = 0;
        int n = c.size;
        while (n-- > 0) {
            sum += c.all[n];
        }
        int i = 0;
        while (i++ < c.size) {
            sum += i;
        }
        return sum + n + i;
    }

    /** The limit changes. */
    static int stores(CountedLoops c) {
        int was = c.size;
        int turns = 0;
        for (int i = 0; i < c.size; i++) {
            c.size--;
            turns++;
        }
        c.size = was;
        return turns;
    }

    /** It can change between two turns. */
    static int looks(CountedLoops c) {
        int sum = 0;
        for (int i = 0; i < now; i++) {
            sum += c.all[i];
        }
        return sum;
    }

    /** Two at a time never meets an odd number. */
    static int far(CountedLoops c) {
        int sum = 0;
        for (int i = 0; i != 2 * c.all.length; i += 2) {
            sum += i;
        }
        return sum;
    }

    static void all(CountedLoops c) {
        System.out.println(field(c) + " " + array(c) + " " + statics(c) + " " + unequal(c) + " " + before(c) + " " + stores(c)
                + " " + looks(c) + " " + far(c));
    }

    public static void main(String[] args) {
        for (int n : new int[] {7, 7, 0, 1, 2, 3, 8, 21}) {
            all(new CountedLoops(n));
        }
    }
}
