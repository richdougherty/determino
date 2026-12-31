import java.io.*;
import java.util.function.*;

/** Class files whose flags contradict each other, for each kind of flag. */
public class ClassFlags extends ClassLoader {
    /** A class file with one field and one method besides its constructor, or none if its flags are 0. */
    static byte[] file(int version, int flags, int field, String method, int ofMethod) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var o = new DataOutputStream(bytes);
        o.writeInt(0xcafebabe);
        o.writeInt(version);
        String[] texts = { "V", "java/lang/Object", "f", "I", method, "()V", "Code" };
        o.writeShort(texts.length + 3);
        for (String t : texts) { o.writeByte(1); o.writeUTF(t); }
        o.writeByte(7); o.writeShort(1);
        o.writeByte(7); o.writeShort(2);
        o.writeShort(flags); o.writeShort(8); o.writeShort(9);
        o.writeShort(0);
        if (field < 0) o.writeShort(0); else { o.writeShort(1); o.writeShort(field); o.writeShort(3); o.writeShort(4); o.writeShort(0); }
        if (ofMethod < 0) o.writeShort(0);
        else {
            boolean code = (ofMethod & 0x500) == 0;
            o.writeShort(1); o.writeShort(ofMethod); o.writeShort(5); o.writeShort(6); o.writeShort(code ? 1 : 0);
            if (code) { o.writeShort(7); o.writeInt(13); o.writeShort(0); o.writeShort(1); o.writeInt(1); o.writeByte(0xb1); o.writeShort(0); o.writeShort(0); }
        }
        o.writeShort(0);
        return bytes.toByteArray();
    }
    static void tries(int version, int flags, int field, String method, int ofMethod) throws IOException {
        byte[] b = file(version, flags, field, method, ofMethod);
        String out;
        try { out = "defined " + Integer.toHexString(new ClassFlags().defineClass("V", b, 0, b.length).getModifiers()); } catch (Throwable t) { out = t.toString().lines().findFirst().get(); }
        System.out.printf("%d %x %x %s %x: %s%n", version, flags, field, method, ofMethod, out);
    }
    public static void main(String[] args) throws IOException {
        for (int v : new int[] { 48, 50, 52, 61 }) {
            for (int f : new int[] { 0x21, 0x1, 0x431, 0x411, 0x201, 0x601, 0x621, 0x4601, 0x2021, 0x2601, 0x8000, 0x4021, 0x29 }) tries(v, f, -1, "m", -1);
            for (int f : new int[] { 1, 3, 5, 6, 7, 0x50, 0x10, 0x40, 0x18, 0x819, 0x4019 }) tries(v, 0x21, f, "m", -1);
            for (int f : new int[] { 0x19, 0x9, 0x18, 0x1019, 0x4019, 0x59, 0x99, 0x819 }) tries(v, 0x601, f, "m", -1);
            for (int f : new int[] { 1, 3, 6, 0x401, 0x411, 0x402, 0x409, 0x421, 0x501, 0xc01, 0x21, 0x31, 0x101, 0x41 }) tries(v, 0x421, -1, "m", f);
            for (int f : new int[] { 1, 0x9, 0x11, 0x21, 0x101, 0x401, 0x41, 0x81 }) tries(v, 0x421, -1, "<init>", f);
            for (int f : new int[] { 0x8, 0x0, 0x9, 0x18 }) tries(v, 0x421, -1, "<clinit>", f);
            for (int f : new int[] { 0x401, 0x400, 0x1, 0x2, 0x9, 0x4, 0x11, 0x21, 0x101, 0xc01, 0x801, 0x402, 0x409, 0x403 }) tries(v, 0x601, -1, "m", f);
        }
    }
}
