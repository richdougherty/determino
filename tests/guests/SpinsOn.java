/** Never rests and never ends. */
public class SpinsOn {
    static volatile long turns;

    public static void main(String[] args) {
        while (true) {
            turns++;
        }
    }
}
