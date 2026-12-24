package examples;

public class Spinner {
    public static long counter;

    public static void main(String[] args) {
        System.out.println("spinning");
        while (true) {
            try {
                counter++;
            } catch (Throwable t) {
                // even a guest that swallows everything can be stopped
            }
        }
    }
}
