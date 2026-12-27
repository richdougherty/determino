/** Two threads that each say that they are there and spin until the other has. */
class Meets {
    static int x;
    static int y;

    public static void main(String[] args) {
        new Thread(() -> {
            x = 1;
            while (y == 0) { }
        }).start();
        new Thread(() -> {
            y = 1;
            while (x == 0) { }
        }).start();
    }
}
