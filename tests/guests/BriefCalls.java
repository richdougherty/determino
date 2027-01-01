/** Calls of methods for which HotSpot has code of its own: each brief, and one after the other. */
public class BriefCalls {
    public static void main(String[] args) {
        int[] from = {1, 2, 3, 4}, to = new int[4];
        int n = 0;
        for (int i = 0; i < 10_000; i++) {
            System.arraycopy(from, 0, to, 0, 4);
            n = Math.max(n, to[i & 3]) + "word".charAt(i & 3);
        }
        System.out.println(n);
    }
}
