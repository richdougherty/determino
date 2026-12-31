import java.security.AccessControlContext;
import java.security.AccessController;
import java.security.PrivilegedExceptionAction;
import java.security.ProtectionDomain;

/// Code that may do nothing uses the first class of a module: the loader reads it by its own right.
@SuppressWarnings("removal")
public class Refused {
    public static void main(String[] args) throws Exception {
        var none = new AccessControlContext(new ProtectionDomain[] {new ProtectionDomain(null, null)});
        ClassLoader loader = Refused.class.getClassLoader();
        System.setSecurityManager(new SecurityManager());
        PrivilegedExceptionAction<Class<?>> loads = () -> Class.forName("app.Main", false, loader);
        System.out.println(AccessController.doPrivileged(loads, none));
    }
}
