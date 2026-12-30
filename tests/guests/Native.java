import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Uses a library of native methods, which the test plays. */
class Native {
    static class NativeException extends Exception {
        NativeException(String message) {
            super(message);
        }
    }

    static native long open(int size, String name);

    static native void close(long handle);

    static native long get(long handle, int at) throws NativeException;

    static native byte[] name(long handle);

    static native int fill(byte[] into, int from, double scale, boolean loud);

    static native int sum(ByteBuffer direct);

    native String describe(Object other, char c, float f);

    public static void main(String[] arguments) throws Exception {
        try {
            name(0);
        } catch (UnsatisfiedLinkError e) {
            System.out.println(e.getMessage());
        }
        if (arguments.length > 0 && new java.io.File(arguments[0]).isAbsolute()) {
            System.load(arguments[0]);
        } else {
            System.loadLibrary("native");
        }
        long handle = open(16, "first");
        System.out.println(get(handle, 1) + " " + new String(name(handle)));
        try {
            get(handle, 9);
        } catch (NativeException e) {
            System.out.println(e + " from " + e.getStackTrace()[0].getMethodName());
        }
        byte[] bytes = new byte[4];
        System.out.println(fill(bytes, 1, 2.5, true) + " " + bytes[0] + " " + bytes[1] + " " + bytes[3]);
        ByteBuffer direct = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 40).putInt(4, 2);
        System.out.println(sum(direct));
        System.out.println(new Native().describe(null, 'x', 0.5f));
        Thread other = new Thread(() -> close(handle), "closer");
        other.start();
        if (arguments.length > 1) {
            System.out.println(get(handle, 0));
        }
        other.join();
        try {
            System.loadLibrary("missing");
        } catch (UnsatisfiedLinkError e) {
            System.out.println(e.getMessage().matches("no missing in java.library.path.*|Can't load missing"));
        }
    }
}
