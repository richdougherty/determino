package nz.rd.determino.world;

import java.util.Arrays;

/**
 * Bytes that a thread read from a connection or wrote to it in one step: one entry of {@link World#traffic}.
 *
 * @param thread the thread
 * @param step the world's step count at that step
 * @param shown the thread and where it stood, such as {@code 0/0/1 "worker" at shop.Client.ask:31, step 350102}
 * @param sent whether the thread wrote the bytes; otherwise it read them
 * @param local the address and port of the thread's end of the connection
 * @param remote the address and port of the other end
 * @param data the bytes
 */
public record Traffic(
        EmulatedThread thread, long step, String shown, boolean sent, String local, String remote, byte[] data) {
    /** Whether the connection has this port at either end. */
    public boolean hasPort(int port) {
        String wanted = Integer.toString(port);
        return wanted.equals(local.substring(local.lastIndexOf(':') + 1))
                || wanted.equals(remote.substring(remote.lastIndexOf(':') + 1));
    }

    /** Two entries are equal if all their parts are, the bytes by their values. */
    @Override
    public boolean equals(Object other) {
        return other instanceof Traffic t && t.thread.equals(thread) && t.step == step && t.shown.equals(shown)
                && t.sent == sent && t.local.equals(local) && t.remote.equals(remote) && Arrays.equals(t.data, data);
    }

    @Override
    public int hashCode() {
        return 31 * shown.hashCode() + Arrays.hashCode(data);
    }

    /** One line, such as {@code 10.0.0.2:49152 -> 10.0.0.1:7000 "ask\n"  1/0/0 "main" at Asks.main:10, step 4100}. */
    @Override
    public String toString() {
        StringBuilder text = new StringBuilder("\"");
        for (byte b : data) {
            switch (b) {
                case '\n' -> text.append("\\n");
                case '\r' -> text.append("\\r");
                case '\t' -> text.append("\\t");
                case '"' -> text.append("\\\"");
                case '\\' -> text.append("\\\\");
                default -> text.append(b >= 0x20 && b < 0x7f ? String.valueOf((char) b) : String.format("\\x%02x", b));
            }
        }
        return local + (sent ? " -> " : " <- ") + remote + " " + text + "\"  " + shown;
    }
}
