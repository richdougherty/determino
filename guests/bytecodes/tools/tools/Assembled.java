package tools;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The programs that are written as instructions, since javac makes them from no Java: classes under
 * {@code programs/bytecodes/assembled}, each of public static methods that give their answer as text, like the
 * programs in Java beside them. {@link #writeTo} puts their class files where the others are.
 */
final class Assembled {
    static final String PACKAGE = "programs/bytecodes/assembled/", TOLD = "programs/bytecodes/Told";
    static final long L1 = 10_000_000_000L, L2 = 20_000_000_000L;

    /** Leaves by calling the {@code Told.of} that takes what is on the stack, and giving its text back. */
    private static void told(Assembler a, Assembler.Code c, String takes) {
        c.op2("invokestatic", a.method(TOLD, "of", "(" + takes + ")Ljava/lang/String;")).op("areturn");
    }

    private static void program(Assembler a, String name, int maxStack, int maxLocals, String takes, Consumer<Assembler.Code> body) {
        Assembler.Code c = a.method(name, "()Ljava/lang/String;", maxStack, maxLocals);
        body.accept(c);
        told(a, c, takes);
    }

    /** pop, pop2, dup and its kin, swap, nop (JVMS 6.5): each form that the instruction's section gives. */
    static Assembler shuffles() {
        Assembler a = new Assembler(PACKAGE + "Shuffles", 49);
        int l1 = a.longer(L1), l2 = a.longer(L2), d = a.doubled(2.5);
        program(a, "nopDoesNothing", 2, 0, "I", c -> c.op("iconst_1").op("nop").op("nop").op("iconst_2").op("nop").op("iadd"));
        program(a, "swapsTheTopTwo", 2, 0, "II", c -> c.op("bipush", 7).op("iconst_2").op("swap"));
        program(a, "popDropsOne", 2, 0, "I", c -> c.op("iconst_1").op("iconst_2").op("pop"));
        program(a, "pop2DropsTwoOfOnePlace", 3, 0, "I", c -> c.op("iconst_1").op("iconst_2").op("iconst_3").op("pop2"));
        program(a, "pop2DropsOneOfTwoPlaces", 3, 0, "I", c -> c.op("iconst_1").op2("ldc2_w", l1).op("pop2"));
        program(a, "dupOnceMore", 2, 0, "II", c -> c.op("iconst_5").op("dup"));
        program(a, "dupX1UnderOne", 3, 0, "III", c -> c.op("iconst_1").op("iconst_2").op("dup_x1"));
        program(a, "dupX2UnderTwoOfOnePlace", 4, 0, "IIII", c -> c.op("iconst_1").op("iconst_2").op("iconst_3").op("dup_x2"));
        program(a, "dupX2UnderOneOfTwoPlaces", 4, 0, "IJI", c -> c.op2("ldc2_w", l1).op("iconst_5").op("dup_x2"));
        program(a, "dup2OfTwoOfOnePlace", 4, 0, "IIII", c -> c.op("iconst_1").op("iconst_2").op("dup2"));
        program(a, "dup2OfOneOfTwoPlaces", 4, 0, "JJ", c -> c.op2("ldc2_w", l1).op("dup2"));
        program(a, "dup2X1TwoUnderOne", 5, 0, "IIIII", c -> c.op("iconst_1").op("iconst_2").op("iconst_3").op("dup2_x1"));
        program(a, "dup2X1ALongUnderOne", 5, 0, "JIJ", c -> c.op("iconst_1").op2("ldc2_w", l1).op("dup2_x1"));
        program(a, "dup2X2TwoUnderTwo", 6, 0, "IIIIII", c -> c.op("iconst_1").op("iconst_2").op("iconst_3").op("iconst_4").op("dup2_x2"));
        program(a, "dup2X2ALongUnderTwo", 6, 0, "JIIJ", c -> c.op("iconst_1").op("iconst_2").op2("ldc2_w", l1).op("dup2_x2"));
        program(a, "dup2X2TwoUnderALong", 6, 0, "IIJII", c -> c.op2("ldc2_w", l1).op("iconst_1").op("iconst_2").op("dup2_x2"));
        program(a, "dup2X2ALongUnderALong", 6, 0, "JJJ", c -> c.op2("ldc2_w", l1).op2("ldc2_w", l2).op("dup2_x2"));
        program(a, "dup2X2ADoubleUnderALong", 6, 0, "DJD", c -> c.op2("ldc2_w", l1).op2("ldc2_w", d).op("dup2_x2"));
        return a;
    }

    /** jsr, jsr_w and ret, which only class files up to version 50 may have (JVMS 4.9.1), and goto_w. */
    static Assembler subroutines() {
        Assembler a = new Assembler(PACKAGE + "Subroutines", 49);
        // The subroutine doubles local 0; between its two calls a hundred is added: ((0 + 3) * 2 + 100) * 2.
        program(a, "jsrAndRetFromTwoPlaces", 2, 2, "I", c -> c.op("iconst_3").op("istore_0").jump("jsr", "double").op("iinc", 0, 100).jump("jsr", "double")
                .jump("goto", "end")
                .label("double").op("astore_1").op("iload_0").op("iconst_2").op("imul").op("istore_0").op("ret", 1)
                .label("end").op("iload_0"));
        program(a, "jsrWAndWideRet", 2, 301, "I", c -> c.op("iconst_3").op("istore_0").jumpWide("jsr_w", "double").op("iinc", 0, 100).jumpWide("jsr_w", "double")
                .jump("goto", "end")
                .label("double").wide("astore", 300).op("iload_0").op("iconst_2").op("imul").op("istore_0").wide("ret", 300)
                .label("end").op("iload_0"));
        // A subroutine that calls another, and each goes back to its own caller.
        program(a, "aSubroutineInASubroutine", 2, 3, "I", c -> c.op("iconst_1").op("istore_0").jump("jsr", "outer").jump("goto", "end")
                .label("outer").op("astore_1").op("iinc", 0, 10).jump("jsr", "inner").op("iinc", 0, 10).op("ret", 1)
                .label("inner").op("astore_2").op("iload_0").op("iconst_3").op("imul").op("istore_0").op("ret", 2)
                .label("end").op("iload_0"));
        program(a, "gotoWForwardsAndBack", 2, 0, "I", c -> c.op("iconst_1").jumpWide("goto_w", "a")
                .label("b").op("bipush", 10).op("iadd").jumpWide("goto_w", "c")
                .label("a").op("iconst_2").op("iadd").jumpWide("goto_w", "b")
                .label("c"));
        return a;
    }

    /** {@code wide} before each instruction that it can stand before (JVMS 6.5 wide), with an index above 255 and with a small one. */
    static Assembler wides() {
        Assembler a = new Assembler(PACKAGE + "Wides", 49);
        program(a, "wideIntAndIinc", 1, 301, "I", c -> c.op("bipush", 7).wide("istore", 300).wideIinc(300, 1000).wideIinc(300, -5).wide("iload", 300));
        program(a, "wideIincByAllOfAShort", 1, 301, "I", c -> c.op("iconst_0").wide("istore", 300).wideIinc(300, 32767).wideIinc(300, 32767).wideIinc(300, -32768)
                .wide("iload", 300));
        program(a, "wideLong", 2, 302, "J", c -> c.op2("ldc2_w", a.longer(L1)).wide("lstore", 300).wide("lload", 300));
        program(a, "wideFloat", 1, 301, "F", c -> c.op("ldc", a.floating(1.5f)).wide("fstore", 300).wide("fload", 300));
        program(a, "wideDouble", 2, 302, "D", c -> c.op2("ldc2_w", a.doubled(2.5)).wide("dstore", 300).wide("dload", 300));
        program(a, "wideReference", 1, 301, "Ljava/lang/Object;", c -> c.op("ldc", a.string("kept")).wide("astore", 300).wide("aload", 300));
        program(a, "wideWhereItIsNotNeeded", 1, 2, "I", c -> c.op("iconst_3").wide("istore", 1).wideIinc(1, 1).wide("iload", 1));
        return a;
    }

    /** Switches at each of the four distances from a multiple of four, and with the fewest and the outermost keys (JVMS 6.5). */
    static Assembler switched() {
        Assembler a = new Assembler(PACKAGE + "Switched", 49);
        String self = a.name;
        for (int nops = 0; nops < 4; nops++) {
            Assembler.Code table = a.method("table" + nops, "(I)I", 1, 1);
            Assembler.Code lookup = a.method("lookup" + nops, "(I)I", 1, 1);
            for (int i = 0; i < nops; i++) {
                table.op("nop");
                lookup.op("nop");
            }
            table.op("iload_0").tableswitch("none", 10, "one", "two", "one")
                    .label("one").op("iconst_1").op("ireturn").label("two").op("iconst_2").op("ireturn").label("none").op("iconst_0").op("ireturn");
            lookup.op("iload_0").lookupswitch("none", new int[] {-5, 0, 1_000_000}, "one", "two", "three")
                    .label("one").op("iconst_1").op("ireturn").label("two").op("iconst_2").op("ireturn").label("three").op("iconst_3").op("ireturn")
                    .label("none").op("iconst_0").op("ireturn");
            int t = a.method(self, "table" + nops, "(I)I"), l = a.method(self, "lookup" + nops, "(I)I");
            program(a, "aTableAfter" + nops + "Nops", 5, 0, "IIIII", c -> c.op("bipush", 9).op2("invokestatic", t).op("bipush", 10).op2("invokestatic", t)
                    .op("bipush", 11).op2("invokestatic", t).op("bipush", 12).op2("invokestatic", t).op("bipush", 13).op2("invokestatic", t));
            program(a, "pairsAfter" + nops + "Nops", 5, 0, "IIIII", c -> c.op("bipush", -5).op2("invokestatic", l).op("iconst_0").op2("invokestatic", l)
                    .op("ldc", a.integer(1_000_000)).op2("invokestatic", l).op("bipush", 7).op2("invokestatic", l).op("bipush", -6).op2("invokestatic", l));
        }
        program(a, "pairsWithNothingButADefault", 1, 0, "I", c -> c.op("iconst_3").lookupswitch("none", new int[0]).label("none").op("bipush", 9));
        // Keys at the two ends of int: the place in the table is the key less the lowest, which must not wrap.
        Assembler.Code low = a.method("lowest", "(I)I", 1, 1);
        low.op("iload_0").tableswitch("none", Integer.MIN_VALUE, "one", "two")
                .label("one").op("iconst_1").op("ireturn").label("two").op("iconst_2").op("ireturn").label("none").op("iconst_0").op("ireturn");
        Assembler.Code high = a.method("highest", "(I)I", 1, 1);
        high.op("iload_0").tableswitch("none", Integer.MAX_VALUE - 1, "one", "two")
                .label("one").op("iconst_1").op("ireturn").label("two").op("iconst_2").op("ireturn").label("none").op("iconst_0").op("ireturn");
        int lo = a.method(self, "lowest", "(I)I"), hi = a.method(self, "highest", "(I)I"), min = a.integer(Integer.MIN_VALUE), max = a.integer(Integer.MAX_VALUE);
        program(a, "aTableAtTheLowestInts", 5, 0, "IIIII", c -> c.op("ldc", min).op2("invokestatic", lo).op("ldc", a.integer(Integer.MIN_VALUE + 1)).op2("invokestatic", lo)
                .op("ldc", a.integer(Integer.MIN_VALUE + 2)).op2("invokestatic", lo).op("ldc", max).op2("invokestatic", lo).op("iconst_0").op2("invokestatic", lo));
        program(a, "aTableAtTheHighestInts", 5, 0, "IIIII", c -> c.op("ldc", max).op2("invokestatic", hi).op("ldc", a.integer(Integer.MAX_VALUE - 1)).op2("invokestatic", hi)
                .op("ldc", a.integer(Integer.MAX_VALUE - 2)).op2("invokestatic", hi).op("ldc", min).op2("invokestatic", hi).op("iconst_0").op2("invokestatic", hi));
        return a;
    }

    /** ldc_w where ldc would do, for each kind that both load (JVMS 6.5 ldc_w). */
    static Assembler pooled() {
        Assembler a = new Assembler(PACKAGE + "Pooled", 49);
        program(a, "ldcWOfAnInt", 1, 0, "I", c -> c.op2("ldc_w", a.integer(123456)));
        program(a, "ldcWOfAFloat", 1, 0, "F", c -> c.op2("ldc_w", a.floating(0.1f)));
        program(a, "ldcWOfAText", 1, 0, "Ljava/lang/Object;", c -> c.op2("ldc_w", a.string("a text")));
        program(a, "ldcAndLdcWOfAClassAreOne", 2, 0, "I", c -> c.op("ldc", a.klass(TOLD)).op2("ldc_w", a.klass(TOLD)).jump("if_acmpeq", "same").op("iconst_0").jump("goto", "end")
                .label("same").op("iconst_1").label("end"));
        return a;
    }

    /**
     * Constants that are loaded by resolving them (JVMS 5.4.3.5, 5.4.3.6): a method type, a method handle, a
     * constant made at first use. No method here branches, so a class of version 55 needs no StackMapTable.
     */
    static Assembler loaded() {
        Assembler a = new Assembler(PACKAGE + "Loaded", 55);
        program(a, "aMethodTypeConstant", 1, 0, "Ljava/lang/Object;", c -> c.op("ldc", a.methodType("(IJ)Ljava/lang/String;")));
        Assembler.Code called = a.method("aMethodHandleConstantCalled", "()Ljava/lang/String;", 2, 0);
        called.op("ldc", a.handle(Assembler.INVOKE_STATIC, a.method(TOLD, "of", "(I)Ljava/lang/String;"))).op("bipush", 42)
                .op2("invokevirtual", a.method("java/lang/invoke/MethodHandle", "invokeExact", "(I)Ljava/lang/String;")).op("areturn");
        int make = a.bootstrap(a.handle(Assembler.INVOKE_STATIC,
                a.method(TOLD, "makeConstant", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;")));
        int x = a.dynamic(make, "x", "Ljava/lang/Object;"), y = a.dynamic(make, "y", "Ljava/lang/Object;");
        int two = a.method(TOLD, "of", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/String;");
        // x, then y, then x again: x is made once, the first time, and is the same thing afterwards.
        program(a, "aConstantMadeAtFirstUse", 2, 0, "Ljava/lang/Object;Ljava/lang/Object;", c -> c.op("ldc", x).op("ldc", y).op2("invokestatic", two).op("ldc", x));
        int makeLong = a.bootstrap(a.handle(Assembler.INVOKE_STATIC, a.method(TOLD, "makeLong", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;)J")));
        program(a, "aLongMadeAtFirstUse", 2, 0, "J", c -> c.op2("ldc2_w", a.dynamic(makeLong, "big", "J")));
        return a;
    }

    /**
     * An int where a byte, a char, a short or a boolean is meant, with no i2b before it: javac always narrows first,
     * and what the machine does with the rest of the int is said for some instructions and not for others (JVMS 6.5
     * bastore, putfield, putstatic and ireturn say it for boolean).
     */
    static Assembler narrowed() {
        Assembler a = new Assembler(PACKAGE + "Narrowed", 49);
        a.staticField("b", "B").staticField("z", "Z").staticField("c", "C").staticField("s", "S");
        String self = a.name;
        int big = a.integer(65536 + 300), minusOne = a.integer(-1), forShort = a.integer(65536 + 40000);
        program(a, "anIntIntoAByteField", 1, 0, "I", c -> c.op("ldc", big).op2("putstatic", a.field(self, "b", "B")).op2("getstatic", a.field(self, "b", "B")));
        program(a, "anIntIntoACharField", 1, 0, "I", c -> c.op("ldc", minusOne).op2("putstatic", a.field(self, "c", "C")).op2("getstatic", a.field(self, "c", "C")));
        program(a, "anIntIntoAShortField", 1, 0, "I", c -> c.op("ldc", forShort).op2("putstatic", a.field(self, "s", "S")).op2("getstatic", a.field(self, "s", "S")));
        program(a, "twoAndThreeIntoABooleanField", 2, 0, "II", c -> c.op("iconst_2").op2("putstatic", a.field(self, "z", "Z")).op2("getstatic", a.field(self, "z", "Z"))
                .op("iconst_3").op2("putstatic", a.field(self, "z", "Z")).op2("getstatic", a.field(self, "z", "Z")));
        program(a, "anIntIntoAByteArray", 4, 0, "I", c -> c.op("iconst_1").op("newarray", 8).op("dup").op("iconst_0").op("ldc", big).op("bastore").op("iconst_0").op("baload"));
        program(a, "anIntIntoACharArray", 4, 0, "I", c -> c.op("iconst_1").op("newarray", 5).op("dup").op("iconst_0").op("ldc", minusOne).op("castore").op("iconst_0").op("caload"));
        program(a, "anIntIntoAShortArray", 4, 0, "I", c -> c.op("iconst_1").op("newarray", 9).op("dup").op("iconst_0").op("ldc", forShort).op("sastore").op("iconst_0")
                .op("saload"));
        program(a, "twoAndThreeIntoABooleanArray", 5, 1, "II", c -> c.op("iconst_2").op("newarray", 4).op("astore_0").op("aload_0").op("iconst_0").op("iconst_2").op("bastore")
                .op("aload_0").op("iconst_1").op("iconst_3").op("bastore").op("aload_0").op("iconst_0").op("baload").op("aload_0").op("iconst_1").op("baload"));
        a.method("asByte", "(I)B", 1, 1).op("iload_0").op("ireturn");
        a.method("asChar", "(I)C", 1, 1).op("iload_0").op("ireturn");
        a.method("asShort", "(I)S", 1, 1).op("iload_0").op("ireturn");
        a.method("asBoolean", "(I)Z", 1, 1).op("iload_0").op("ireturn");
        program(a, "anIntReturnedAsAByte", 1, 0, "I", c -> c.op("ldc", big).op2("invokestatic", a.method(self, "asByte", "(I)B")));
        program(a, "anIntReturnedAsAChar", 1, 0, "I", c -> c.op("ldc", minusOne).op2("invokestatic", a.method(self, "asChar", "(I)C")));
        program(a, "anIntReturnedAsAShort", 1, 0, "I", c -> c.op("ldc", forShort).op2("invokestatic", a.method(self, "asShort", "(I)S")));
        program(a, "twoAndThreeReturnedAsABoolean", 2, 0, "II", c -> c.op("iconst_2").op2("invokestatic", a.method(self, "asBoolean", "(I)Z")).op("iconst_3")
                .op2("invokestatic", a.method(self, "asBoolean", "(I)Z")));
        program(a, "anIntPassedAsAByte", 1, 0, "I", c -> c.op("ldc", big).op2("invokestatic", a.method(TOLD, "asInt", "(B)I")));
        program(a, "anIntPassedAsAChar", 1, 0, "I", c -> c.op("ldc", minusOne).op2("invokestatic", a.method(TOLD, "asInt", "(C)I")));
        program(a, "anIntPassedAsAShort", 1, 0, "I", c -> c.op("ldc", forShort).op2("invokestatic", a.method(TOLD, "asInt", "(S)I")));
        program(a, "twoPassedAsABoolean", 1, 0, "I", c -> c.op("iconst_2").op2("invokestatic", a.method(TOLD, "asInt", "(Z)I")));
        return a;
    }

    static List<Assembler> all() {
        return List.of(shuffles(), subroutines(), wides(), switched(), pooled(), loaded(), narrowed());
    }

    /** Writes the class files under a folder of the class path; answers their classes' names, with dots. */
    static List<String> writeTo(Path classes) {
        List<String> names = new ArrayList<>();
        for (Assembler a : all()) {
            try {
                Path file = classes.resolve(a.name + ".class");
                Files.createDirectories(file.getParent());
                Files.write(file, a.bytes());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            names.add(a.name.replace('/', '.'));
        }
        return names;
    }

    private Assembled() {}
}
