import io.aeron.*; import io.aeron.driver.*; import io.aeron.logbuffer.FragmentHandler; import org.agrona.concurrent.*; import java.util.concurrent.atomic.*;
public class Aerons {
    public static void main(String[] a) {
        MediaDriver.Context x = new MediaDriver.Context().aeronDirectoryName("aeron-dir").dirDeleteOnStart(true).dirDeleteOnShutdown(true).threadingMode(ThreadingMode.SHARED).sharedIdleStrategy(new SleepingMillisIdleStrategy(1)).termBufferSparseFile(true).publicationTermBufferLength(65536).ipcTermBufferLength(65536);
        try (MediaDriver d = MediaDriver.launch(x); Aeron c = Aeron.connect(new Aeron.Context().aeronDirectoryName("aeron-dir").idleStrategy(new SleepingMillisIdleStrategy(1)))) { for (String ch : new String[] {"aeron:ipc", "aeron:udp?endpoint=127.0.0.1:20121"}) {
            try (Subscription s = c.addSubscription(ch, 10); Publication p = c.addPublication(ch, 10)) { UnsafeBuffer b = new UnsafeBuffer(new byte[64]); IdleStrategy idle = new SleepingMillisIdleStrategy(1); AtomicInteger n = new AtomicInteger(); for (int i = 0; i < 5; i++) { int k = b.putStringAscii(0, "m" + i); while (p.offer(b, 0, k) < 0) idle.idle(); }
                FragmentHandler h = (f, at, len, e) -> { System.out.print(f.getStringAscii(at) + " "); n.incrementAndGet(); }; while (n.get() < 5) idle.idle(s.poll(h, 10)); System.out.println(ch); } } } System.out.println("closed");
    }
}
