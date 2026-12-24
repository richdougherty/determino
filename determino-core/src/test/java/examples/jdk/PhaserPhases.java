package examples.jdk;
import java.util.concurrent.*;
public class PhaserPhases {
    public static void main(String[] a) throws Exception {
        Phaser ph = new Phaser(1); StringBuffer sb = new StringBuffer();
        Runnable task = () -> { sb.append(ph.getPhase()).append(' '); ph.arriveAndAwaitAdvance(); sb.append(ph.getPhase()).append(' '); ph.arriveAndDeregister(); };
        Thread t1 = new Thread(task), t2 = new Thread(task); ph.register(); ph.register(); t1.start(); t2.start();
        ph.arriveAndAwaitAdvance(); sb.append("main@").append(ph.getPhase()).append(' '); t1.join(); t2.join(); ph.arriveAndDeregister();
        System.out.println(sb + "terminated=" + ph.isTerminated());
    }
}
