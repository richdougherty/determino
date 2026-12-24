package examples.jdk;
import java.util.concurrent.*; import java.util.concurrent.atomic.AtomicInteger;
public class BlockingQueues {
    public static void main(String[] a) throws Exception {
        String part = a[0]; StringBuilder sb = new StringBuilder();
        if (part.equals("loop")) {
            for (BlockingQueue<Integer> q : new BlockingQueue[] { new ArrayBlockingQueue<>(4), new LinkedBlockingQueue<>(4), new PriorityBlockingQueue<>(), new LinkedTransferQueue<>(), new LinkedBlockingDeque<>() }) {
                AtomicInteger sum = new AtomicInteger(); int n = 100;
                Thread p = new Thread(() -> { for (int i = 0; i < n; i++) try { q.put(i); } catch (Exception e) {} });
                p.start(); int got = 0; while (got < n) { Integer v; try { v = q.poll(1, TimeUnit.SECONDS); } catch (Exception e) { v = null; } if (v == null) break; sum.addAndGet(v); got++; }
                p.join(); sb.append(q.getClass().getSimpleName()).append('=').append(sum).append('/').append(got).append(' ');
            }
        } else if (part.equals("delay")) {
            BlockingQueue<Delayed> dq = new DelayQueue<>(); long t0 = System.nanoTime();
            dq.put(new Delayed() { public long getDelay(TimeUnit u) { return u.convert(50 - (System.nanoTime() - t0) / 1_000_000, TimeUnit.MILLISECONDS); } public int compareTo(Delayed o) { return 0; } });
            Delayed d = dq.poll(10, TimeUnit.MILLISECONDS); long t1 = System.nanoTime(); Delayed d2 = dq.take(); long t2 = System.nanoTime();
            sb.append("delay early=").append(d).append(" at10ms=").append((t1 - t0) / 1_000_000).append(" gotAt=").append((t2 - t0) / 1_000_000);
        } else if (part.equals("sync")) {
            SynchronousQueue<Integer> sq = new SynchronousQueue<>(); AtomicInteger r = new AtomicInteger();
            Thread t = new Thread(() -> { try { r.set(sq.take()); } catch (Exception e) {} }); t.start(); sq.put(7); t.join(); sb.append("sync=").append(r);
        }
        System.out.println(sb);
    }
}
