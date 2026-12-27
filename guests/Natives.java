/** Native methods that no library has. */
public class Natives {
    static native int of(String a, int[] b);

    native long other();

    /** The JDK has some of this name, that do nothing. */
    static native void registerNatives();

    interface Does {
        void it() throws Throwable;
    }

    static void says(Does does) {
        try {
            does.it();
            System.out.println("it went well");
        } catch (Throwable e) {
            System.out.println(e + ", because of " + e.getCause());
        }
    }

    public static void main(String[] args) {
        for (int i = 0; i < 2; i++) says(() -> of("", null));
        says(() -> new Natives().other());
        says(Natives::registerNatives);
        says(() -> Natives.class.getDeclaredMethod("other").invoke(new Natives()));
        try {
            of("", null);
        } catch (UnsatisfiedLinkError e) {
            for (StackTraceElement f : e.getStackTrace()) System.out.println(f.getMethodName() + " " + f.isNativeMethod());
        }
    }
}
