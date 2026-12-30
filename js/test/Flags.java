public class Flags {
    static int x, y, sawX, sawY;

    public static void main(String[] args) throws Exception {
        Thread a = new Thread(() -> { x = 1; sawY = y; }, "a");
        Thread b = new Thread(() -> { y = 1; sawX = x; }, "b");
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(sawX + " " + sawY);
    }
}
