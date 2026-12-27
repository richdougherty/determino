/** Bound to the emulated machine's network by name; there is no such class on a real JVM. */
public class Net {
    static void send(int machine, int port, String text) {
        send0(machine, port, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    static String receive(int port) {
        return new String(receive0(port), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static native void send0(int machine, int port, byte[] bytes);

    private static native byte[] receive0(int port);
}
