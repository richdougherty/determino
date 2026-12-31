import java.io.*;

/** Class files with a constant that only a module's own file may have, and files of Java 6 with code that can't be right. */
public class WrongFiles extends ClassLoader {
    final byte[] bytes;

    WrongFiles(byte[] bytes) {
        super(WrongFiles.class.getClassLoader());
        this.bytes = bytes;
    }

    @Override
    protected Class<?> findClass(String name) {
        return defineClass(name, bytes, 0, bytes.length);
    }

    /** The class Made below RuntimeException, with one constant with this tag, and one method with this code. */
    static byte[] file(int version, int tag, String name, String descriptor, int... code) throws IOException {
        var all = new ByteArrayOutputStream();
        var o = new DataOutputStream(all);
        o.writeInt(0xcafebabe);
        o.writeInt(version);
        String[] texts = { "Made", "java/lang/RuntimeException", "java/lang/Object", name, descriptor, "Code", "<init>", "()V" };
        o.writeShort(texts.length + 7);
        for (String t : texts) { o.writeByte(1); o.writeUTF(t); }
        for (int i = 1; i <= 3; i++) { o.writeByte(7); o.writeShort(i); } // 9, 10, 11
        o.writeByte(12); o.writeShort(7); o.writeShort(8); // 12
        o.writeByte(10); o.writeShort(11); o.writeShort(12); // 13: Object's constructor
        o.writeByte(tag); o.writeShort(1); // 14
        o.writeShort(0x21); o.writeShort(9); o.writeShort(10); o.writeShort(0); o.writeShort(0);
        o.writeShort(1);
        o.writeShort(name.equals("<init>") ? 1 : 9); o.writeShort(4); o.writeShort(5); o.writeShort(1);
        o.writeShort(6); o.writeInt(12 + code.length);
        o.writeShort(2); o.writeShort(2); o.writeInt(code.length);
        for (int b : code) o.writeByte(b);
        o.writeShort(0); o.writeShort(0);
        o.writeShort(0);
        return all.toByteArray();
    }

    static void tries(String what, byte[] file) {
        try {
            System.out.println(what + ": " + Class.forName("Made", true, new WrongFiles(file)));
        } catch (Throwable t) {
            // The rest of a VerifyError shows the code.
            System.out.println(what + ": " + t.getClass().getName() + ": " + String.valueOf(t.getMessage()).lines().findFirst().get());
        }
    }

    public static void main(String[] a) throws Exception {
        for (int version : new int[] { 50, 52, 61 }) {
            for (int tag : new int[] { 7, 19, 20 }) {
                tries(version + ", a constant with tag " + tag, file(version, tag, "m", "()V", 0xb1));
            }
        }
        for (int version : new int[] { 50, 52 }) {
            tries(version + ", another class's constructor", file(version, 7, "<init>", "()V", 0x2a, 0xb7, 0, 13, 0xb1));
            tries(version + ", an int as an object", file(version, 7, "m", "()Ljava/lang/Object;", 0x04, 0xb0));
            tries(version + ", nothing on the stack", file(version, 7, "m", "()V", 0x57, 0xb1));
            // Neither has a StackMapTable, which files of Java 6 may leave out.
            tries(version + ", a branch without types", file(version, 7, "m", "()V", 0x03, 0x9a, 0, 4, 0xb1, 0xb1));
            tries(version + ", code after a jump without types", file(version, 7, "m", "()V", 0xa7, 0, 3, 0xb1));
        }
    }
}
