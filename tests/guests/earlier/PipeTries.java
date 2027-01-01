import java.nio.ByteBuffer;
import java.nio.channels.*;
/** A pipe that has nothing now, or no room, and threads that wait at one until it is closed or they are interrupted. */
public class PipeTries {
    public static void main(String[] a) throws Exception {
        Pipe p = Pipe.open();
        p.source().configureBlocking(false);
        System.out.println("nothing there: " + p.source().read(ByteBuffer.allocate(8)) + " " + p.source().read(new ByteBuffer[] { ByteBuffer.allocate(8), ByteBuffer.allocate(2) }));
        p.sink().configureBlocking(false);
        long n = 0; int w; while ((w = p.sink().write(ByteBuffer.allocate(1000))) > 0) n += w;
        System.out.println("full: " + w + " " + (n > 1000));
        p.sink().close(); p.source().close();
        Pipe q = Pipe.open();
        Thread t = new Thread(() -> { try { q.source().read(ByteBuffer.allocate(8)); } catch (Exception e) { System.out.println(e); } });
        t.start(); Thread.sleep(100); q.source().close(); t.join();
        Pipe r = Pipe.open();
        Thread u = new Thread(() -> { try { r.source().read(ByteBuffer.allocate(8)); } catch (Exception e) { System.out.println(e); } });
        u.start(); Thread.sleep(100); u.interrupt(); u.join();
    }
}
