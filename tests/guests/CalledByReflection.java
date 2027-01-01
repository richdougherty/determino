import java.lang.invoke.MethodHandles;

/** Methods that go by who calls them, called by reflection: that isn't one of the caller's that they see. */
public class CalledByReflection {
    static class Own { }

    public static void main(String[] args) throws Exception {
        System.out.println(Class.class.getMethod("forName", String.class).invoke(null, "CalledByReflection$Own"));
        System.out.println(MethodHandles.class.getMethod("lookup").invoke(null));
        // An interrupt from before waits for who asks for it.
        Thread.currentThread().interrupt();
        System.gc();
        System.out.println(Thread.interrupted());
        Thread.currentThread().interrupt();
        System.runFinalization();
        System.out.println(Thread.interrupted() + " " + Thread.interrupted());
    }
}
