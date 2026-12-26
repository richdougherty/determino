/** Makes a known number of objects of known sizes. */
public class Allocates {
    static class Node {
        int first;
        Object second;
        byte third;
    }

    public static void main(String[] args) {
        Object[] all = new Object[1000];
        for (int i = 0; i < 1000; i++) {
            all[i] = i % 2 == 0 ? new Node() : new long[10];
        }
        // Not kept by anything: they were made all the same.
        for (int i = 0; i < 300; i++) {
            new Node();
        }
    }
}
