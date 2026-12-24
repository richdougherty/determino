package examples;

public class DaemonSpinner {
    static volatile long spins;

    public static void main(String[] args) {
        Thread spinner = new Thread(() -> {
            while (true) {
                spins++;
            }
        });
        spinner.setDaemon(true);
        spinner.start();
        System.out.println("main done");
    }
}
