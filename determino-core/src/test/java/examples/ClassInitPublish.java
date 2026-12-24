package examples;

/** Objects built in a static initialiser are safely published to every thread by class initialisation. */
public class ClassInitPublish {
    static final class Config {
        int port;

        Config(int port) {
            this.port = port;
        }
    }

    static final class Holder {
        static final Config CONFIG = new Config(8080);
    }

    public static void main(String[] args) throws InterruptedException {
        int[] seen = new int[2];
        Thread a = new Thread(() -> seen[0] = Holder.CONFIG.port);
        Thread b = new Thread(() -> seen[1] = Holder.CONFIG.port);
        a.start();
        b.start();
        a.join();
        b.join();
        System.out.println(seen[0] + " " + seen[1]);
    }
}
