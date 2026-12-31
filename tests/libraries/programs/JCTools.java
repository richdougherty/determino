import org.jctools.queues.*; import org.jctools.maps.*;
public class JCTools {
    public static void main(String[] a) throws Exception {
        for (MessagePassingQueue<Integer> q : java.util.List.<MessagePassingQueue<Integer>>of(new SpscArrayQueue<>(8), new MpscArrayQueue<>(8), new MpmcArrayQueue<>(8), new MpscUnboundedArrayQueue<>(4), new MpscLinkedQueue<>())) {
            Thread t = new Thread(() -> { for (int i = 1; i <= 100; i++) { while (!q.relaxedOffer(i)) { Thread.yield(); } } }); t.start(); int sum = 0; for (int n = 0; n < 100; ) { Integer i = q.relaxedPoll(); if (i == null) { Thread.yield(); } else { sum += i; n++; } } t.join(); System.out.println(q.getClass().getSimpleName() + " " + sum);
        }
        NonBlockingHashMap<String, Integer> m = new NonBlockingHashMap<>(); for (int i = 0; i < 50; i++) { m.merge("k" + i % 5, 1, Integer::sum); } System.out.println(new java.util.TreeMap<>(m));
    }
}
