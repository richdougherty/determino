package tools;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes a class file from instructions given by name: for the programs that javac makes from no Java (swap, jsr and
 * ret, goto_w, wide where it isn't needed, a stack instruction on values of two places, a constant that is a method
 * handle or made at first use). Written from the class file's format in JVMS SE 21 chapter 4; it knows no more of an
 * instruction than its number and takes its operands as they are given. No StackMapTable: a class of version 49 is
 * checked without one (4.10.2), and so is a method of a later version that never branches.
 */
final class Assembler {
    static final int PUBLIC = 1, STATIC = 8;
    /** Kinds of method handle (JVMS 4.4.8). */
    static final int GET_STATIC = 2, INVOKE_VIRTUAL = 5, INVOKE_STATIC = 6;

    final String name;
    private final int version;
    private final ByteArrayOutputStream pool = new ByteArrayOutputStream();
    private final DataOutputStream poolOut = new DataOutputStream(pool);
    private final Map<String, Integer> made = new LinkedHashMap<>();
    private int next = 1;
    private final List<Code> methods = new ArrayList<>();
    private final List<int[]> fields = new ArrayList<>();
    private final List<int[]> bootstraps = new ArrayList<>();

    Assembler(String name, int version) {
        this.name = name;
        this.version = version;
    }

    private interface Writes {
        void to(DataOutputStream out) throws IOException;
    }

    private int constant(String key, int places, Writes w) {
        Integer at = made.get(key);
        if (at == null) {
            at = next;
            next += places;
            made.put(key, at);
            try {
                w.to(poolOut);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return at;
    }

    int utf8(String text) {
        return constant("utf8 " + text, 1, o -> { o.writeByte(1); o.writeUTF(text); });
    }

    int integer(int v) {
        return constant("int " + v, 1, o -> { o.writeByte(3); o.writeInt(v); });
    }

    int floating(float v) {
        return constant("float " + Float.floatToRawIntBits(v), 1, o -> { o.writeByte(4); o.writeInt(Float.floatToRawIntBits(v)); });
    }

    /** A long: it takes two places in the pool (4.4.5). */
    int longer(long v) {
        return constant("long " + v, 2, o -> { o.writeByte(5); o.writeLong(v); });
    }

    int doubled(double v) {
        return constant("double " + Double.doubleToRawLongBits(v), 2, o -> { o.writeByte(6); o.writeLong(Double.doubleToRawLongBits(v)); });
    }

    int klass(String internalName) {
        int n = utf8(internalName);
        return constant("class " + internalName, 1, o -> { o.writeByte(7); o.writeShort(n); });
    }

    int string(String text) {
        int n = utf8(text);
        return constant("string " + text, 1, o -> { o.writeByte(8); o.writeShort(n); });
    }

    private int nameAndType(String n, String desc) {
        int a = utf8(n), b = utf8(desc);
        return constant("nat " + n + " " + desc, 1, o -> { o.writeByte(12); o.writeShort(a); o.writeShort(b); });
    }

    private int member(int tag, String owner, String n, String desc) {
        int k = klass(owner), nat = nameAndType(n, desc);
        return constant(tag + " " + owner + "." + n + desc, 1, o -> { o.writeByte(tag); o.writeShort(k); o.writeShort(nat); });
    }

    int field(String owner, String n, String desc) {
        return member(9, owner, n, desc);
    }

    int method(String owner, String n, String desc) {
        return member(10, owner, n, desc);
    }

    int interfaceMethod(String owner, String n, String desc) {
        return member(11, owner, n, desc);
    }

    int handle(int kind, int ref) {
        return constant("handle " + kind + " " + ref, 1, o -> { o.writeByte(15); o.writeByte(kind); o.writeShort(ref); });
    }

    int methodType(String desc) {
        int d = utf8(desc);
        return constant("type " + desc, 1, o -> { o.writeByte(16); o.writeShort(d); });
    }

    /** A bootstrap method and the constants it is given; answers its number in the class's table (4.7.23). */
    int bootstrap(int handle, int... args) {
        int[] row = new int[args.length + 1];
        row[0] = handle;
        System.arraycopy(args, 0, row, 1, args.length);
        bootstraps.add(row);
        return bootstraps.size() - 1;
    }

    /** A constant made at first use by a bootstrap method (4.4.10, CONSTANT_Dynamic). */
    int dynamic(int bootstrap, String n, String desc) {
        int nat = nameAndType(n, desc);
        return constant("dynamic " + bootstrap + " " + n + desc, 1, o -> { o.writeByte(17); o.writeShort(bootstrap); o.writeShort(nat); });
    }

    Assembler staticField(String n, String desc) {
        fields.add(new int[] {PUBLIC | STATIC, utf8(n), utf8(desc)});
        return this;
    }

    /** A public static method; its instructions follow. */
    Code method(String n, String desc, int maxStack, int maxLocals) {
        Code c = new Code(utf8(n), utf8(desc), maxStack, maxLocals);
        methods.add(c);
        return c;
    }

    /** One method's instructions. Jumps name labels, which are placed with {@link #label}. */
    final class Code {
        private final int nameIndex, descIndex, maxStack, maxLocals;
        private final ByteArrayOutputStream code = new ByteArrayOutputStream();
        private final Map<String, Integer> labels = new LinkedHashMap<>();
        /** A jump's operand to fill in: where it is, how many bytes, from which instruction's pc, to which label. */
        private record Fix(int at, int bytes, int from, String label) {}
        private final List<Fix> fixes = new ArrayList<>();
        private final List<String[]> handlers = new ArrayList<>();

        Code(int nameIndex, int descIndex, int maxStack, int maxLocals) {
            this.nameIndex = nameIndex;
            this.descIndex = descIndex;
            this.maxStack = maxStack;
            this.maxLocals = maxLocals;
        }

        int here() {
            return code.size();
        }

        /** An instruction by name, with its operand bytes as they are in the class file. */
        Code op(String mnemonic, int... bytes) {
            code.write(Instructions.of(mnemonic));
            for (int b : bytes) {
                code.write(b);
            }
            return this;
        }

        /** An instruction whose operand is one number of two bytes: a place in the pool, a short. */
        Code op2(String mnemonic, int operand) {
            return op(mnemonic, operand >> 8 & 0xff, operand & 0xff);
        }

        /** {@code wide} before an instruction on a local: the index is two bytes (6.5 wide). */
        Code wide(String mnemonic, int local) {
            return op("wide", Instructions.of(mnemonic), local >> 8 & 0xff, local & 0xff);
        }

        Code wideIinc(int local, int by) {
            return op("wide", Instructions.of("iinc"), local >> 8 & 0xff, local & 0xff, by >> 8 & 0xff, by & 0xff);
        }

        Code label(String label) {
            if (labels.put(label, here()) != null) {
                throw new IllegalStateException("two labels " + label);
            }
            return this;
        }

        private void offset(int bytes, int from, String label) {
            fixes.add(new Fix(here(), bytes, from, label));
            for (int i = 0; i < bytes; i++) {
                code.write(0);
            }
        }

        /** A jump with an offset of two bytes: goto, jsr, the ifs. */
        Code jump(String mnemonic, String label) {
            int from = here();
            code.write(Instructions.of(mnemonic));
            offset(2, from, label);
            return this;
        }

        /** goto_w, jsr_w: an offset of four bytes. */
        Code jumpWide(String mnemonic, String label) {
            int from = here();
            code.write(Instructions.of(mnemonic));
            offset(4, from, label);
            return this;
        }

        private void s4(int v) {
            code.write(v >> 24 & 0xff);
            code.write(v >> 16 & 0xff);
            code.write(v >> 8 & 0xff);
            code.write(v & 0xff);
        }

        private int switchStart(String mnemonic) {
            int from = here();
            code.write(Instructions.of(mnemonic));
            while (here() % 4 != 0) {
                code.write(0);
            }
            return from;
        }

        /** tableswitch: the keys {@code low} and upwards, one label for each. */
        Code tableswitch(String otherwise, int low, String... targets) {
            int from = switchStart("tableswitch");
            offset(4, from, otherwise);
            s4(low);
            s4(low + targets.length - 1);
            for (String t : targets) {
                offset(4, from, t);
            }
            return this;
        }

        /** lookupswitch: keys in rising order, a label for each. */
        Code lookupswitch(String otherwise, int[] keys, String... targets) {
            int from = switchStart("lookupswitch");
            offset(4, from, otherwise);
            s4(keys.length);
            for (int i = 0; i < keys.length; i++) {
                s4(keys[i]);
                offset(4, from, targets[i]);
            }
            return this;
        }

        /** A row of the exception table: between two labels, a thrown thing of this class (null: any) goes to a third. */
        Code handler(String from, String to, String target, String type) {
            handlers.add(new String[] {from, to, target, type});
            return this;
        }

        private int at(String label) {
            Integer pc = labels.get(label);
            if (pc == null) {
                throw new IllegalStateException("no label " + label);
            }
            return pc;
        }

        private void writeTo(DataOutputStream out, int codeName) throws IOException {
            byte[] bytes = code.toByteArray();
            for (Fix f : fixes) {
                int offset = at(f.label) - f.from;
                for (int i = 0; i < f.bytes; i++) {
                    bytes[f.at + i] = (byte) (offset >> 8 * (f.bytes - 1 - i));
                }
            }
            out.writeShort(PUBLIC | STATIC);
            out.writeShort(nameIndex);
            out.writeShort(descIndex);
            out.writeShort(1);
            out.writeShort(codeName);
            out.writeInt(12 + bytes.length + 8 * handlers.size());
            out.writeShort(maxStack);
            out.writeShort(maxLocals);
            out.writeInt(bytes.length);
            out.write(bytes);
            out.writeShort(handlers.size());
            for (String[] h : handlers) {
                out.writeShort(at(h[0]));
                out.writeShort(at(h[1]));
                out.writeShort(at(h[2]));
                out.writeShort(h[3] == null ? 0 : klass(h[3]));
            }
            out.writeShort(0);
        }
    }

    /** The class file. */
    byte[] bytes() {
        try {
            // Everything the pool needs is named before the pool is written.
            int self = klass(name), above = klass("java/lang/Object"), codeName = utf8("Code");
            int bootstrapName = bootstraps.isEmpty() ? 0 : utf8("BootstrapMethods");
            for (Code c : methods) {
                for (String[] h : c.handlers) {
                    if (h[3] != null) {
                        klass(h[3]);
                    }
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(0xCAFEBABE);
            out.writeShort(0);
            out.writeShort(version);
            out.writeShort(next);
            out.write(pool.toByteArray());
            out.writeShort(PUBLIC | 0x20); // ACC_SUPER, as every class since 1.0.2 has it
            out.writeShort(self);
            out.writeShort(above);
            out.writeShort(0);
            out.writeShort(fields.size());
            for (int[] f : fields) {
                out.writeShort(f[0]);
                out.writeShort(f[1]);
                out.writeShort(f[2]);
                out.writeShort(0);
            }
            out.writeShort(methods.size());
            for (Code c : methods) {
                c.writeTo(out, codeName);
            }
            if (bootstraps.isEmpty()) {
                out.writeShort(0);
            } else {
                out.writeShort(1);
                out.writeShort(bootstrapName);
                int length = 2;
                for (int[] b : bootstraps) {
                    length += 4 + 2 * (b.length - 1);
                }
                out.writeInt(length);
                out.writeShort(bootstraps.size());
                for (int[] b : bootstraps) {
                    out.writeShort(b[0]);
                    out.writeShort(b.length - 1);
                    for (int i = 1; i < b.length; i++) {
                        out.writeShort(b[i]);
                    }
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
