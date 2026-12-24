package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;

class StoreSourcesTest {
    /** A constant as a boolean field holds it: the JVM keeps the low bit, so 2 is false. */
    @Test
    void aBooleanConstantIsItsLowBit() {
        assertEquals(false, StoreSources.as(2, "Z"));
        assertEquals(true, StoreSources.as(3, "Z"));
    }

    /**
     * A method that touches no field isn't analysed: there is nothing to source or contain, and the analysis was a
     * sixth of rewriting's CPU. Seen here by a method the analyzer would reject (it pops an empty stack): skipped, it
     * counts as analysed, with nothing found.
     */
    @Test
    void aMethodWithNoFieldAccessIsNotAnalysed() {
        ClassNode cn = new ClassNode();
        cn.name = "Example";
        MethodNode noFields = method();
        noFields.instructions.add(new InsnNode(Opcodes.POP));
        noFields.instructions.add(new InsnNode(Opcodes.RETURN));
        StoreSources skipped = new StoreSources(cn, noFields);
        assertTrue(skipped.analysed);
        assertTrue(skipped.stores.isEmpty());

        MethodNode withField = method();
        withField.instructions.add(new InsnNode(Opcodes.POP));
        withField.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, "Example", "x", "I"));
        withField.instructions.add(new InsnNode(Opcodes.POP));
        withField.instructions.add(new InsnNode(Opcodes.RETURN));
        assertFalse(new StoreSources(cn, withField).analysed, "the same fault, with a field read, is analysed");
    }

    static Object ref;
    static int count;

    /** A loop whose counter is a constant at first, in a method that stores no int-like field. */
    static long loopStoringAReference(int[] a) {
        long t = 0;
        for (int i = 0; i < 10; i++) {
            t += i;
            ref = a;
        }
        return t;
    }

    /** The same loop, storing its counter in an int field: the counter's constants are followed. */
    static long loopStoringAnInt(int[] a) {
        long t = 0;
        for (int i = 0; i < 10; i++) {
            t += i;
            count = i;
        }
        return t;
    }

    /**
     * Constants are followed only in a method that stores a field whose constants are kept (int-like or long): a
     * constant local in a loop grows by a value a pass, up to {@link StoreSources#MAX_CONSTANTS}, so the loop is
     * gone over that many more times. Most methods store no such field, and their loops are gone over once or twice.
     */
    @Test
    void aLoopIsGoneOverAgainOnlyWhereConstantsAreKept() throws Exception {
        ClassNode cn = new ClassNode();
        try (var in = StoreSourcesTest.class.getResourceAsStream("StoreSourcesTest.class")) {
            new org.objectweb.asm.ClassReader(in.readAllBytes()).accept(cn, 0);
        }
        MethodNode reference = cn.methods.stream().filter(m -> m.name.equals("loopStoringAReference")).findFirst().get();
        MethodNode integer = cn.methods.stream().filter(m -> m.name.equals("loopStoringAnInt")).findFirst().get();
        StoreSources r = new StoreSources(cn, reference);
        StoreSources i = new StoreSources(cn, integer);
        int size = reference.instructions.size();
        assertTrue(r.analysed && i.analysed);
        // Today 17 and 121, of 34 instructions each: the int's loop is gone over about seven times as often.
        assertTrue(r.interpreted < size, r.interpreted + " interpreted, of " + size + " instructions");
        assertTrue(i.interpreted > 4 * r.interpreted, i.interpreted + " interpreted, against " + r.interpreted);
    }

    private static MethodNode method() {
        MethodNode m = new MethodNode(Opcodes.ACC_STATIC, "m", "()V", null, null);
        m.maxStack = 1;
        m.maxLocals = 0;
        return m;
    }
}
