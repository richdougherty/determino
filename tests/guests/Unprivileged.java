import java.lang.ref.WeakReference;
import java.security.AccessControlContext;
import java.security.AccessControlException;
import java.security.AccessController;
import java.security.Permission;
import java.security.PrivilegedAction;
import java.security.ProtectionDomain;

/** Code that may do nothing asks for a collection: the threads that the JVM starts for that are not the program's. */
@SuppressWarnings("removal")
public class Unprivileged {
    static WeakReference<Object> weak;

    public static void main(String[] args) throws Exception {
        AccessControlContext none =
            new AccessControlContext(new ProtectionDomain[] {new ProtectionDomain(null, null)});
        ThreadGroup above = Thread.currentThread().getThreadGroup().getParent();
        weak = new WeakReference<>(new Object());
        System.setSecurityManager(new SecurityManager() {
            @Override
            public void checkPermission(Permission p) {
                AccessController.checkPermission(p);
            }
        });
        AccessController.doPrivileged((PrivilegedAction<Object>) () -> {
            try {
                new Thread(above, "one of the system's");
                System.out.println("a thread in the system's group");
            } catch (AccessControlException e) {
                System.out.println(e.getMessage());
            }
            System.gc();
            return null;
        }, none);
        System.out.println(weak.get());
    }
}
