import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** One thread writes a line and makes it safe, with a lock held that another thread waits for no longer than 200 ms. */
public class Journal {
    static final ReentrantLock lock = new ReentrantLock();
    static final CountDownLatch writing = new CountDownLatch(1);

    static void append(String line) {
        lock.lock();
        writing.countDown();
        try (FileChannel file = FileChannel.open(Path.of("/tmp/journal"), StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            file.write(ByteBuffer.wrap((line + "\n").getBytes()));
            file.force(false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            lock.unlock();
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread writer = new Thread(() -> append("order 1"));
        writer.start();
        writing.await();
        if (lock.tryLock(200, TimeUnit.MILLISECONDS)) {
            append("order 2");
            lock.unlock();
        } else {
            System.out.println("order 2 is lost: the journal is busy");
        }
        writer.join();
    }
}
