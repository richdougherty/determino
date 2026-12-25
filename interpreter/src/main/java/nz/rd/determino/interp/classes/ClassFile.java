package nz.rd.determino.interp.classes;

import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;

/**
 * What a class file has that a JVM hands on as it stands (JVMS chapter 4): the attributes as bytes, and the constants
 * those bytes point to by number. Annotations are the use of it: the JDK reads them itself, out of the attribute's
 * bytes and the class's constant pool. Everything else of a class file comes parsed, as a ClassNode.
 */
public final class ClassFile {
    /** The attributes of the class itself, for {@link #attribute}. */
    public static final String CLASS = "";

    private final byte[] file;
    private final ClassReader reader;
    private final char[] buffer;
    private final Map<String, byte[]> attributes = new HashMap<>();

    public ClassFile(byte[] file) {
        this.file = file;
        this.reader = new ClassReader(file);
        this.buffer = new char[reader.getMaxStringLength()];
        // After the constants: access, this, super, the interfaces, the fields, the methods, the class's attributes.
        int at = reader.header + 6;
        at += 2 + 2 * reader.readUnsignedShort(at);
        for (int kind = 0; kind < 2; kind++) {
            int members = reader.readUnsignedShort(at);
            at += 2;
            for (int i = 0; i < members; i++) {
                String member = reader.readUTF8(at + 2, buffer) + " " + reader.readUTF8(at + 4, buffer);
                at = attributes(member, at + 6);
            }
        }
        attributes(CLASS, at);
    }

    private int attributes(String of, int at) {
        int n = reader.readUnsignedShort(at);
        at += 2;
        for (int i = 0; i < n; i++) {
            String name = reader.readUTF8(at, buffer);
            int length = reader.readInt(at + 2);
            attributes.put(of + "/" + name, java.util.Arrays.copyOfRange(file, at + 6, at + 6 + length));
            if (of.equals(CLASS) && name.equals("Record")) {
                int part = at + 8;
                for (int k = reader.readUnsignedShort(at + 6); k > 0; k--) {
                    part = attributes(component(reader.readUTF8(part, buffer)), part + 4);
                }
            }
            at += 6 + length;
        }
        return at;
    }

    /** What names a field or method for {@link #attribute}. A field and a method never share it: their descriptors differ. */
    public static String member(String name, String desc) {
        return name + " " + desc;
    }

    /** What names a component of a record for {@link #attribute}. */
    public static String component(String name) {
        return "component " + name;
    }

    /** The bytes of an attribute of the class ({@link #CLASS}) or of a {@link #member}, without its name and length; or null. */
    public byte[] attribute(String of, String name) {
        return attributes.get(of + "/" + name);
    }

    /** The class file's version: the major number, and the minor one in the upper half. */
    public int version() {
        return reader.readInt(4);
    }

    /** The class's own access flags, as they stand in the file. */
    public int access() {
        return reader.readUnsignedShort(reader.header);
    }

    public int constants() {
        return reader.getItemCount();
    }

    /** The kind of a constant (JVMS table 4.4-B), or 0 for a number that names none. */
    public int tag(int index) {
        int at = index <= 0 || index >= reader.getItemCount() ? 0 : reader.getItem(index);
        return at == 0 ? 0 : file[at - 1];
    }

    public int intAt(int index) {
        return reader.readInt(reader.getItem(index));
    }

    public long longAt(int index) {
        return reader.readLong(reader.getItem(index));
    }

    public String utf8At(int index) {
        // The reader takes a place in the file that holds the constant's number, and not the number.
        int at = reader.getItem(index);
        int length = reader.readUnsignedShort(at);
        byte[] data = new byte[length + 2];
        System.arraycopy(file, at, data, 0, length + 2);
        try {
            return new java.io.DataInputStream(new java.io.ByteArrayInputStream(data)).readUTF();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The text or the name that a constant of a string or of a class points to. */
    public String nameAt(int index) {
        return utf8At(reader.readUnsignedShort(reader.getItem(index)));
    }
}
