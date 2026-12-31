import com.lmax.disruptor.*; import com.lmax.disruptor.dsl.*;
public class LmaxDisruptor {
    static class E { long v; }
    public static void main(String[] a) throws Exception {
        long[] sum = new long[2]; Disruptor<E> d = new Disruptor<>(E::new, 16, r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }, ProducerType.SINGLE, new BlockingWaitStrategy());
        d.handleEventsWith((e, s, end) -> sum[0] += e.v).then((e, s, end) -> sum[1] += e.v * 2); RingBuffer<E> r = d.start(); for (int i = 1; i <= 100; i++) { r.publishEvent((e, s, v) -> e.v = v, (long) i); } d.shutdown(); System.out.println(sum[0] + " " + sum[1]);
    }
}
