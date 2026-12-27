package tools;

import java.util.List;

/**
 * The instructions of the Java Virtual Machine by number (JVMS SE 21, chapter 7, "Opcode Mnemonics by Opcode"), and
 * how long each is with its operands (6.5, each instruction's "Format"). The numbers 202, 254 and 255 are kept for a
 * machine's own use (6.2) and are in no class file.
 */
public final class Instructions {
    public static final List<String> NAMES = List.of(("nop aconst_null iconst_m1 iconst_0 iconst_1 iconst_2 iconst_3 iconst_4 iconst_5 lconst_0 lconst_1 fconst_0 fconst_1"
            + " fconst_2 dconst_0 dconst_1 bipush sipush ldc ldc_w ldc2_w iload lload fload dload aload iload_0 iload_1 iload_2 iload_3 lload_0 lload_1 lload_2 lload_3"
            + " fload_0 fload_1 fload_2 fload_3 dload_0 dload_1 dload_2 dload_3 aload_0 aload_1 aload_2 aload_3 iaload laload faload daload aaload baload caload saload"
            + " istore lstore fstore dstore astore istore_0 istore_1 istore_2 istore_3 lstore_0 lstore_1 lstore_2 lstore_3 fstore_0 fstore_1 fstore_2 fstore_3"
            + " dstore_0 dstore_1 dstore_2 dstore_3 astore_0 astore_1 astore_2 astore_3 iastore lastore fastore dastore aastore bastore castore sastore"
            + " pop pop2 dup dup_x1 dup_x2 dup2 dup2_x1 dup2_x2 swap iadd ladd fadd dadd isub lsub fsub dsub imul lmul fmul dmul idiv ldiv fdiv ddiv irem lrem frem drem"
            + " ineg lneg fneg dneg ishl lshl ishr lshr iushr lushr iand land ior lor ixor lxor iinc i2l i2f i2d l2i l2f l2d f2i f2l f2d d2i d2l d2f i2b i2c i2s"
            + " lcmp fcmpl fcmpg dcmpl dcmpg ifeq ifne iflt ifge ifgt ifle if_icmpeq if_icmpne if_icmplt if_icmpge if_icmpgt if_icmple if_acmpeq if_acmpne"
            + " goto jsr ret tableswitch lookupswitch ireturn lreturn freturn dreturn areturn return getstatic putstatic getfield putfield"
            + " invokevirtual invokespecial invokestatic invokeinterface invokedynamic new newarray anewarray arraylength athrow checkcast instanceof"
            + " monitorenter monitorexit wide multianewarray ifnull ifnonnull goto_w jsr_w").split(" "));

    public static final int WIDE = 196, TABLESWITCH = 170, LOOKUPSWITCH = 171, IINC = 132;

    /** The number of an instruction by its name. */
    public static int of(String name) {
        int op = NAMES.indexOf(name);
        if (op < 0) {
            throw new IllegalArgumentException("no instruction " + name);
        }
        return op;
    }

    public static String name(int op) {
        return op < NAMES.size() ? NAMES.get(op) : "the unused number " + op;
    }

    /** The first place after a switch's opcode that is a multiple of four from the method's start (6.5 tableswitch). */
    static int padded(int pc) {
        return (pc + 4) & ~3;
    }

    static int s4(byte[] code, int at) {
        return (code[at] & 0xff) << 24 | (code[at + 1] & 0xff) << 16 | (code[at + 2] & 0xff) << 8 | (code[at + 3] & 0xff);
    }

    /** How many bytes the instruction at {@code pc} takes, operands and padding with it. */
    public static int length(byte[] code, int pc) {
        int op = code[pc] & 0xff;
        if (op == WIDE) {
            return (code[pc + 1] & 0xff) == IINC ? 6 : 4;
        }
        if (op == TABLESWITCH) {
            int at = padded(pc);
            return at + 12 + 4 * (s4(code, at + 8) - s4(code, at + 4) + 1) - pc;
        }
        if (op == LOOKUPSWITCH) {
            int at = padded(pc);
            return at + 8 + 8 * s4(code, at + 4) - pc;
        }
        if (op == 16 || op == 18 || (op >= 21 && op <= 25) || (op >= 54 && op <= 58) || op == 169 || op == 188) {
            return 2;
        }
        if (op == 17 || op == 19 || op == 20 || op == IINC || (op >= 153 && op <= 168) || (op >= 178 && op <= 184) || op == 187 || op == 189 || op == 192 || op == 193
                || op == 198 || op == 199) {
            return 3;
        }
        if (op == 197) {
            return 4;
        }
        if (op == 185 || op == 186 || op == 200 || op == 201) {
            return 5;
        }
        return 1;
    }

    /**
     * The code of each method of a class file, as its bytes are (JVMS 4.1, 4.6, 4.7.3): to see which instructions a
     * class has in the forms it has them in, which a reader that makes one form of several does not show. By the
     * method's name and descriptor.
     */
    public static java.util.Map<String, byte[]> codes(byte[] classFile) {
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(classFile));
            in.skipBytes(8);
            int count = in.readUnsignedShort();
            String[] utf = new String[count];
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> utf[i] = in.readUTF();
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        i++;
                    }
                    case 7, 8, 16, 19, 20 -> in.skipBytes(2);
                    case 15 -> in.skipBytes(3);
                    default -> throw new IllegalArgumentException("constant of kind " + tag);
                }
            }
            in.skipBytes(6);
            in.skipBytes(2 * in.readUnsignedShort());
            java.util.Map<String, byte[]> codes = new java.util.LinkedHashMap<>();
            for (int members = 0; members < 2; members++) { // the fields, then the methods
                for (int n = in.readUnsignedShort(); n > 0; n--) {
                    in.skipBytes(2);
                    String member = utf[in.readUnsignedShort()] + utf[in.readUnsignedShort()];
                    for (int a = in.readUnsignedShort(); a > 0; a--) {
                        String attribute = utf[in.readUnsignedShort()];
                        byte[] body = new byte[in.readInt()];
                        in.readFully(body);
                        if (members == 1 && attribute.equals("Code")) {
                            codes.put(member, java.util.Arrays.copyOfRange(body, 8, 8 + s4(body, 4)));
                        }
                    }
                }
            }
            return codes;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private Instructions() {}
}
