package examples.jdk;

import java.util.Random;
import java.util.SplittableRandom;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.ThreadLocalRandom;

/** Everything in a program that the host would make different in every run. */
public final class Chance {
    private Chance() {}

    static volatile long firedAt = -1;

    public static String draw() throws InterruptedException {
        String randoms = new Random().nextInt(1000) + " " + (int) (Math.random() * 1000) + " " + ThreadLocalRandom.current().nextInt(1000)
                + " " + new SplittableRandom().nextInt(1000) + " " + new java.security.SecureRandom().nextInt(1000) + " "
                + java.util.UUID.randomUUID().toString().substring(0, 8);
        try {
            randoms += " " + java.security.SecureRandom.getInstance("SHA1PRNG").nextInt(1000);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        String names = new Thread(() -> { }).getName() + " " + new Thread(() -> { }).getName();
        long start = System.nanoTime();
        Timer timer = new Timer("timer", true);
        timer.schedule(new TimerTask() {
            @Override
            public void run() {
                firedAt = (System.nanoTime() - start) / 1_000_000;
            }
        }, 100);
        Thread.sleep(500);
        timer.cancel();
        return randoms + " | " + names + " | fired at " + firedAt + " ms";
    }
}
