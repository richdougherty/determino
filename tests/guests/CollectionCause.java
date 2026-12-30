import com.sun.management.GarbageCollectionNotificationInfo;
import java.lang.management.ManagementFactory;
import java.util.concurrent.SynchronousQueue;
import javax.management.NotificationEmitter;
import javax.management.openmbean.CompositeData;

/** Makes arrays until it is told why there was a collection. */
class CollectionCause {
    static byte[] last;

    public static void main(String[] args) throws Exception {
        var told = new SynchronousQueue<String>();
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            ((NotificationEmitter) bean).addNotificationListener((notice, handed) ->
                told.offer(GarbageCollectionNotificationInfo.from((CompositeData) notice.getUserData()).getGcCause()), null, null);
        }
        String cause;
        while ((cause = told.poll(1, java.util.concurrent.TimeUnit.MILLISECONDS)) == null) last = new byte[1 << 20];
        System.out.println(cause);
        System.exit(0);
    }
}
