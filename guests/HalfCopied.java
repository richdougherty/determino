/** Copies an array, and another thread counts what is there of it. */
class HalfCopied {
    public static void main(String[] args) throws Exception {
        int[] from = new int[1000], to = new int[1000];
        java.util.Arrays.fill(from, 1);
        Thread counts = new Thread(() -> {
            int n = 0;
            for (int i : to) {
                n += i;
            }
            System.out.println(n);
        });
        counts.start();
        System.arraycopy(from, 0, to, 0, 1000);
        counts.join();
    }
}
