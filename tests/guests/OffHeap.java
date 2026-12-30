import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;
import sun.misc.Unsafe;

/** Uses memory outside the heap as it shouldn't: each word is one way. Unsafe makes a size a multiple of 8. */
public class OffHeap {
    static final Unsafe U = unsafe();
    static final long BYTES = Unsafe.ARRAY_BYTE_BASE_OFFSET;
    static volatile long shared;
    static volatile boolean freed;

    static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static void free(long at) {
        U.freeMemory(at);
    }

    static MappedByteBuffer map() throws Exception {
        Path p = Files.write(Path.of("/tmp/mapped"), new byte[] {5, 6, 7, 8});
        try (FileChannel c = FileChannel.open(p)) {
            return c.map(FileChannel.MapMode.READ_ONLY, 0, 4);
        }
    }

    public static void main(String[] words) throws Exception {
        String way = words[0];
        long at = U.allocateMemory(24);
        if (!way.startsWith("unwritten")) {
            U.setMemory(at, 24, (byte) 7);
        }
        System.out.println(switch (way) {
            case "right" -> {
                long to = U.reallocateMemory(at, 100);
                U.putLong(to + 92, U.getLong(to) + 1);
                U.putByte(to + 99, (byte) 3);
                long less = U.reallocateMemory(to, 8);
                long value = U.getLong(less);
                free(less);
                free(0);
                yield value == 0x0707070707070707L && less == to;
            }
            case "loads after free" -> {
                free(at);
                int sum = 0;
                for (int i = 0; i < 6; i++) {
                    sum += U.getInt(at + 4 * i);
                }
                yield sum + U.getInt(at);
            }
            case "load after free" -> {
                free(at);
                yield U.getInt(at + 4);
            }
            case "store after free" -> {
                free(at);
                U.putInt(at, 1);
                yield U.getInt(at);
            }
            case "swap after free" -> {
                free(at);
                yield U.compareAndSwapInt(null, at, 0x07070707, 1);
            }
            case "copy after free" -> {
                byte[] to = new byte[24];
                free(at);
                U.copyMemory(null, at, to, BYTES, 24);
                yield to[23];
            }
            case "double free" -> {
                free(at);
                free(at);
                yield "freed";
            }
            case "free inside" -> {
                free(at + 8);
                yield "freed";
            }
            case "free of nothing" -> {
                free(1L << 40);
                yield "freed";
            }
            case "past the end" -> U.getByte(at + 24);
            case "partly past the end" -> U.getLong(at + 20);
            case "before the beginning" -> U.getByte(at - 1);
            case "set past the end" -> {
                U.setMemory(at, 25, (byte) 1);
                yield "set";
            }
            case "null" -> U.getInt(8L);
            case "buffer" -> {
                ByteBuffer b = ByteBuffer.allocateDirect(8);
                U.invokeCleaner(b);
                yield b.get(3);
            }
            case "checksum" -> {
                ByteBuffer b = ByteBuffer.allocateDirect(8);
                U.invokeCleaner(b);
                CRC32 sum = new CRC32();
                sum.update(b);
                yield sum.getValue();
            }
            case "write" -> {
                ByteBuffer b = ByteBuffer.allocateDirect(8);
                U.invokeCleaner(b);
                try (FileChannel c = FileChannel.open(Path.of("/tmp/written"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                    yield c.write(b);
                }
            }
            case "read" -> {
                Path p = Files.write(Path.of("/tmp/read"), new byte[8]);
                ByteBuffer b = ByteBuffer.allocateDirect(8);
                U.invokeCleaner(b);
                try (FileChannel c = FileChannel.open(p)) {
                    yield c.read(b);
                }
            }
            case "unmapped" -> {
                MappedByteBuffer b = map();
                U.invokeCleaner(b);
                yield b.get(1);
            }
            case "mapped twice" -> {
                MappedByteBuffer a = map(), b = map();
                U.invokeCleaner(a);
                yield b.get(1);
            }
            case "stale" -> {
                shared = at;
                free(at);
                freed = true;
                Thread other = new Thread(() -> {
                    long mine = U.allocateMemory(24);
                    U.putInt(mine, 42);
                    shared = mine;
                }, "other");
                other.start();
                other.join();
                yield (shared == at) + " " + U.getInt(at);
            }
            case "unwritten" -> U.getInt(at);
            case "unwritten, partly" -> {
                U.putShort(at, (short) 1);
                yield U.getInt(at);
            }
            case "unwritten, copied" -> {
                long to = U.allocateMemory(24);
                U.putInt(at + 16, 9);
                U.copyMemory(at, to, 24);
                int last = U.getInt(to + 16);
                System.out.println("last " + last);
                yield U.getInt(to + 12);
            }
            case "unwritten, taken" -> {
                byte[] to = new byte[24];
                U.copyMemory(null, at, to, BYTES, 24);
                yield to[0];
            }
            // The JDK writes noughts into it when it makes it.
            case "written by the JDK" -> ByteBuffer.allocateDirect(4).getInt(0);
            default -> throw new IllegalArgumentException(way);
        });
    }
}
