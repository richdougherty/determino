package examples.jdk;

/** A permission check, as logback's start makes one. The JDK reads its security policy at the first in a JVM. */
public final class ChecksAPermission {
    private ChecksAPermission() {}

    @SuppressWarnings("removal")
    public static String checks() {
        try {
            java.security.AccessController.checkPermission(new RuntimePermission("getClassLoader"));
            return "allowed";
        } catch (java.security.AccessControlException e) {
            return "denied";
        }
    }
}
