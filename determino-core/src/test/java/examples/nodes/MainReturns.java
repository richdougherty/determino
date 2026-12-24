package examples.nodes;

import nz.rd.determino.Guest;

/** A process whose main method returns at once, leaving a worker that prints ten seconds later which life it is of. */
public final class MainReturns {
    private MainReturns() {}

    public static void serve(boolean daemon) {
        String before = Guest.diskRead("lives");
        int life = before == null ? 1 : Integer.parseInt(before) + 1;
        Guest.diskWrite("lives", String.valueOf(life));
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(10_000 - (life - 1) * 1_000L);
            } catch (InterruptedException e) {
                return;
            }
            System.out.println("worker of life " + life);
        });
        worker.setDaemon(daemon);
        worker.start();
    }
}
