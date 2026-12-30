import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/** Calls the main method of the named class while there is a second thread, which does nothing. */
public class WithIdleThread {
    public static void main(String[] args) throws Throwable {
        Thread other = new Thread(LockSupport::park);
        other.setDaemon(true);
        other.start();
        var main = Class.forName(args[0]).getDeclaredMethod("main", String[].class);
        begin();
        main.invoke(null, (Object) Arrays.copyOfRange(args, 1, args.length));
    }

    static void begin() {
    }
}
