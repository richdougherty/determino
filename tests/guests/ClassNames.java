import java.io.*;
import java.util.*;

/** Class files with names and descriptors that can't be, in each place that has one. */
public class ClassNames extends ClassLoader {
    static final String[] PLACES = {
        "nothing", "class", "name and type", "field", "method", "interface method", "invokedynamic", "dynamic",
        "method type", "a field of its own", "a method of its own", "constructor handle", "static handle",
        "a field of its own, twice", "a method of its own, twice", "an interface, twice", "a tag of a constant",
    };

    static byte[] file(int version, String place, String name, String descriptor) throws IOException {
        var pool = new ByteArrayOutputStream();
        var o = new DataOutputStream(pool);
        int n = 0;
        // 1 to 8: V, Object, Code, BootstrapMethods, b, its descriptor, the name, the descriptor.
        for (String t : new String[] { "V", "java/lang/Object", "Code", "BootstrapMethods", "b",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;",
                name, descriptor }) {
            o.writeByte(1); o.writeUTF(t); n++;
        }
        o.writeByte(7); o.writeShort(1); n++; // 9: V
        o.writeByte(7); o.writeShort(2); n++; // 10: Object
        o.writeByte(12); o.writeShort(5); o.writeShort(6); n++; // 11
        o.writeByte(10); o.writeShort(9); o.writeShort(11); n++; // 12
        // Not in files from before Java 7.
        if (version >= 51) { o.writeByte(15); o.writeByte(6); o.writeShort(12); } else { o.writeByte(3); o.writeInt(1); }
        n++; // 13
        if (place.equals("class")) { o.writeByte(7); o.writeShort(7); n++; }
        else if (place.equals("method type")) { o.writeByte(16); o.writeShort(8); n++; }
        else if (place.contains("tag")) { o.writeByte(Integer.parseInt(name)); o.writeInt(0x00010001); n++; }
        else if (place.startsWith("an ")) { o.writeByte(1); o.writeUTF("java/lang/Runnable"); o.writeByte(7); o.writeShort(14); n += 2; }
        else if (!place.startsWith("a") && !place.equals("nothing")) {
            o.writeByte(12); o.writeShort(7); o.writeShort(8); n++; // 14
            int tag = switch (place) {
                case "field" -> 9;
                case "method", "constructor handle", "static handle" -> 10;
                case "interface method" -> 11;
                case "invokedynamic" -> 18;
                case "dynamic" -> 17;
                default -> 0;
            };
            if (tag != 0) { o.writeByte(tag); o.writeShort(tag > 11 ? 0 : 9); o.writeShort(14); n++; }
            if (place.endsWith("handle")) { o.writeByte(15); o.writeByte(place.startsWith("c") ? 8 : 6); o.writeShort(15); n++; }
        }
        var bytes = new ByteArrayOutputStream();
        var f = new DataOutputStream(bytes);
        f.writeInt(0xcafebabe);
        f.writeInt(version);
        f.writeShort(n + 1);
        f.write(pool.toByteArray());
        f.writeShort(0x421); f.writeShort(9); f.writeShort(10);
        int times = place.endsWith("twice") ? 2 : 1;
        if (place.startsWith("an ")) { f.writeShort(2); f.writeShort(15); f.writeShort(15); } else f.writeShort(0);
        if (place.contains("field of")) { f.writeShort(times); for (int i = 0; i < times; i++) { f.writeShort(1); f.writeShort(7); f.writeShort(8); f.writeShort(0); } } else f.writeShort(0);
        if (place.contains("method of")) { f.writeShort(times); for (int i = 0; i < times; i++) { f.writeShort(0x401); f.writeShort(7); f.writeShort(8); f.writeShort(0); } } else f.writeShort(0);
        if (version < 51) { f.writeShort(0); return bytes.toByteArray(); }
        f.writeShort(1);
        f.writeShort(4); f.writeInt(6); f.writeShort(1); f.writeShort(13); f.writeShort(0);
        return bytes.toByteArray();
    }

    static String tries(byte[] b) {
        try {
            return "defined " + new ClassNames().defineClass("V", b, 0, b.length).getName();
        } catch (Throwable t) {
            return t.toString().lines().findFirst().get();
        }
    }

    public static void main(String[] args) throws IOException {
        var names = new ArrayList<>(List.of("a", "", "a.b", "a;b", "a[b", "a/b", "/a", "a/", "a//b", "<a", "a>", "<init>", "<clinit>", "a b", "1", "\u00e9", "[I", "[", "[Lb;", "[Lb", "[b", "[V", "[".repeat(256) + "I"));
        var descriptors = List.of("I", "", "V", "Lb;", "L;", "Lb", "La.b;", "La//b;", "[I", "[", "[V", "II", "()V", "()I", "(I)V", "(", "()", "(V)V", "(La;[J)[La/b;", "()VV", "(I", "([)V", "(La.b;)V", "(" + "J".repeat(127) + ")V", "(" + "J".repeat(128) + ")V", "[".repeat(255) + "I", "[".repeat(256) + "I");
        for (String place : PLACES) {
            boolean kinds = place.contains("tag");
            var cases = new LinkedHashMap<String, byte[]>();
            boolean fields = place.contains("field") || place.equals("dynamic") || place.startsWith("name");
            for (String name : kinds ? List.<String>of() : names) cases.put(shown(name), file(61, place, name, fields ? "I" : name.startsWith("<") ? "()V" : "()I"));
            if (!place.equals("class") && !kinds) for (String d : descriptors) {
                cases.put(shown(d) + " of m", file(61, place, "m", d));
                if (d.startsWith("(")) cases.put(shown(d) + " of <init>", file(61, place, "<init>", d));
                if (d.startsWith("(")) cases.put(shown(d) + " of <clinit>", file(61, place, "<clinit>", d));
            }
            if (!kinds) for (String name : List.of("a", "1", "a b", "a-b", "a/b", "a//b", "", "[La-b;", "<a")) {
                cases.put(shown(name) + " before 5", file(48, place, name, fields ? "La;" : "(La-b;)V"));
            }
            if (kinds) {
                for (int version : new int[] { 48, 51, 53, 55, 61 }) for (int tag : new int[] { 0, 2, 13, 14, 15, 16, 17, 18, 19, 20, 21, 255 }) {
                    // Others of these are as they should be, but for what they lead to.
                    if (tag < 15 || tag > 18 || version == 48 && tag != 15 || version < 55 && tag == 17) {
                        // Of a module it has two bytes, not four.
                        if ((tag == 19 || tag == 20) && version >= 53) continue;
                        cases.put(tag + " in version " + version, file(version, place, tag + "", "I"));
                    }
                }
            }
            for (var c : cases.entrySet()) {
                System.out.println(place + ", " + c.getKey() + ": " + shown(tries(c.getValue())));
                if (place.equals("nothing") || place.endsWith("twice")) break;
            }
        }
    }

    /** Without what makes a line long. */
    static String shown(String s) {
        return s.replace("\u00e9", "e'").replaceAll("\\[{20,}", "[[...").replaceAll("J{20,}", "JJ...");
    }
}
