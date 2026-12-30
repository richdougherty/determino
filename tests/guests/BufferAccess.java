import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Two threads each, for the compiler: plain accesses to a buffer in the heap and to one outside it. */
public class BufferAccess {
    abstract static class Buffer extends Moves.Move {
        final ByteBuffer direct = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        final ByteBuffer inHeap = ByteBuffer.allocate(16).order(ByteOrder.nativeOrder());

        /** What wasn't run yet a compiler leaves to the interpreter. */
        Buffer() {
            direct.putInt(0, direct.getInt(8));
            inHeap.putInt(0, inHeap.getInt(8));
        }
    }

    /** A load of a field, then a store to the buffer; and the other way about. */
    static final class Direct extends Buffer {
        int a() { int i = x; direct.putInt(8, 1); return i; }
        int b() { int i = direct.getInt(8); x = 1; return i; }
        public static void main(String[] args) throws Exception { new Direct().run(new Direct()); }
    }

    static final class InHeap extends Buffer {
        int a() { int i = x; inHeap.putInt(8, 1); return i; }
        int b() { int i = inHeap.getInt(8); x = 1; return i; }
        public static void main(String[] args) throws Exception { new InHeap().run(new InHeap()); }
    }

    /** One thread says by a plain store that the buffer is filled. */
    static final class Filled extends Buffer {
        int a() { direct.putInt(0, 1); direct.putInt(8, 1); return 0; }
        int b() { int i = direct.getInt(8), j = direct.getInt(0); return 10 * i + j; }
        public static void main(String[] args) throws Exception { new Filled().run(new Filled()); }
    }
}
