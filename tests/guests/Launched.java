/** What the `java` command and the JVM say of how it was started. */
public class Launched {
    public static void main(String[] args) {
        for (String name : new String[] {"sun.java.command", "sun.java.launcher", "sun.boot.library.path", "java.library.path"}) {
            System.out.println(name + "=" + System.getProperty(name));
        }
        try {
            System.loadLibrary("missing");
        } catch (UnsatisfiedLinkError e) {
            System.out.println(e.getMessage());
        }
    }
}
