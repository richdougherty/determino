package examples.jdk;

import java.lang.invoke.MethodHandles;

/** A library that generates a class beside the program's own, unless one of that name is there already, as CGLIB does. */
public final class DefinesAClass {
    private DefinesAClass() {}

    public static String once() throws Exception {
        String name = "examples.jdk.Generated";
        String found;
        try {
            found = "found " + Class.forName(name).getSimpleName();
        } catch (ClassNotFoundException e) {
            found = "none yet";
        }
        if (found.equals("none yet")) {
            MethodHandles.lookup().defineClass(bytes(name.replace('.', '/')));
        }
        return found;
    }

    /** {@code class Generated {}}, by hand: JDK 21 has no public way to write one. */
    private static byte[] bytes(String name) throws java.io.IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        var out = new java.io.DataOutputStream(bytes);
        out.writeInt(0xCAFEBABE);
        out.writeInt(65);
        out.writeShort(5);
        out.writeByte(1);
        out.writeUTF(name);
        out.writeByte(7);
        out.writeShort(1);
        out.writeByte(1);
        out.writeUTF("java/lang/Object");
        out.writeByte(7);
        out.writeShort(3);
        out.writeShort(0x21);
        out.writeShort(2);
        out.writeShort(4);
        out.writeInt(0); // No interfaces, no fields.
        out.writeInt(0); // No methods, no attributes.
        return bytes.toByteArray();
    }
}
