package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import nz.rd.determino.internal.engine.Config;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link ReferenceSources} gives each reference the sources {@link SourceInterpreter} gives it, and every primitive
 * one shared value: so {@link DependencySites} and {@link MonitorHooks}, which follow references only, find what
 * they found with {@link SourceInterpreter}, more cheaply (its joins were an eighth of rewriting's CPU).
 */
class ReferenceSourcesTest {
    /** A local slot that is an int on one path and a reference on the other, joined, then reused for a reference. */
    static Object sink;

    static Object reusesASlot(boolean b, Object o) {
        if (b) {
            int i = 5;
            i++;
            sink = i;
        } else {
            Object x = o;
            sink = x;
        }
        Object y = o;
        long n = 0;
        for (int k = 0; k < 3; k++) {
            n += k;
            y = b ? y : sink;
        }
        return n > 0 ? y : null;
    }

    @Test
    void referencesHaveSourceInterpretersSourcesAndPrimitivesShareOneValue() throws Exception {
        int slots = 0;
        for (String c : new String[] {
            ReferenceSourcesTest.class.getName().replace('.', '/'),
            "java/util/concurrent/ConcurrentHashMap",
            "java/util/concurrent/locks/AbstractQueuedSynchronizer",
            "java/util/concurrent/ForkJoinPool"
        }) {
            slots += compare(c);
        }
        assertTrue(slots > 100_000, slots + " slots compared");
    }

    private static int compare(String internalName) throws IOException, AnalyzerException {
        ClassNode cn = new ClassNode();
        try (InputStream in = ClassLoader.getSystemResourceAsStream(internalName + ".class")) {
            new ClassReader(in.readAllBytes()).accept(cn, ClassReader.SKIP_FRAMES);
        }
        int compared = 0;
        for (MethodNode m : cn.methods) {
            if (m.instructions.size() == 0) {
                continue;
            }
            Frame<BasicValue>[] types = new Analyzer<>(new BasicInterpreter()).analyze(cn.name, m);
            Frame<SourceValue>[] all = new Analyzer<>(new SourceInterpreter()).analyze(cn.name, m);
            Frame<SourceValue>[] refs = new Analyzer<>(new ReferenceSources()).analyze(cn.name, m);
            for (int i = 0; i < types.length; i++) {
                if (types[i] == null) {
                    continue;
                }
                for (int j = 0; j < types[i].getLocals() + types[i].getStackSize(); j++) {
                    boolean local = j < types[i].getLocals();
                    int k = local ? j : j - types[i].getLocals();
                    BasicValue t = local ? types[i].getLocal(k) : types[i].getStack(k);
                    SourceValue a = local ? all[i].getLocal(k) : all[i].getStack(k);
                    SourceValue r = local ? refs[i].getLocal(k) : refs[i].getStack(k);
                    String where = cn.name + "." + m.name + m.desc + " insn " + i + (local ? " local " : " stack ") + k;
                    Type type = t.getType();
                    if (type == null || t == BasicValue.RETURNADDRESS_VALUE) {
                        continue; // Unset, or one type on one path and another on another: never read.
                    }
                    if (type.getSort() >= Type.ARRAY) {
                        // SourceInterpreter gives a parameter or an exception no source, also where it is joined with a value that has one.
                        assertEquals(
                                a.insns,
                                r.insns.stream()
                                        .filter(s -> !(s instanceof ReferenceSources.Given))
                                        .collect(java.util.stream.Collectors.toSet()),
                                where);
                    } else {
                        assertTrue(ReferenceSources.untracked(r), where);
                        assertEquals(1, r.insns.size(), where);
                    }
                    compared++;
                }
            }
        }
        return compared;
    }

    /**
     * Rhino's interpreter, a loop of 4,800 instructions, took {@link OutsideUses} 3 s, which with the analyses beside it was
     * more than the 6 s a run may take no step for. The bound is far more than it takes now.
     */
    @Test
    @Tag("reproducer")
    void aBigLoopsSharedObjectsAreFoundSoon() {
        MethodNode m = loop(300, 40);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(Set.of(), OutsideUses.shared("Big", m)));
    }

    /** A run whose thread is in such an analysis for more than the 6 s with no step isn't ended as one that hangs. */
    @Test
    @Tag("reproducer")
    void aRunThatWaitsForABigClassToBeRewrittenIsNotAHang() {
        MethodNode m = loop(100, 40);
        Outcome o = Engine.run(
                main -> {
                    long end = System.nanoTime() + 7_000_000_000L;
                    while (System.nanoTime() < end) {
                        try {
                            new Analyzer<>(new ReferenceSources()).analyze("Big", m);
                        } catch (AnalyzerException e) {
                            throw new AssertionError(e);
                        }
                    }
                    main.emit("done");
                },
                new Config(Oracle.usual()));
        assertEquals(List.of("done"), o.output(), o.toString());
    }

    /** An interpreter's loop: a switch in a loop, each case setting some of many locals. */
    private static MethodNode loop(int cases, int locals) {
        MethodNode m = new MethodNode(Opcodes.ACC_STATIC, "loop", "(ILjava/lang/Object;)Ljava/lang/String;", null, null);
        for (int l = 0; l < locals; l++) {
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitVarInsn(Opcodes.ASTORE, 2 + l);
        }
        Label top = new Label(), end = new Label();
        Label[] at = new Label[cases];
        for (int c = 0; c < cases; c++) {
            at[c] = new Label();
        }
        m.visitLabel(top);
        m.visitVarInsn(Opcodes.ILOAD, 0);
        m.visitTableSwitchInsn(0, cases - 1, end, at);
        for (int c = 0; c < cases; c++) {
            m.visitLabel(at[c]);
            for (int k = 0; k < 4; k++) {
                m.visitVarInsn(Opcodes.ALOAD, 2 + (c + 7 * k) % locals);
                m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "toString", "()Ljava/lang/String;", false);
                m.visitVarInsn(Opcodes.ASTORE, 2 + (c + k) % locals);
            }
            m.visitJumpInsn(Opcodes.GOTO, c % 3 == 0 && c + 1 < cases ? at[c + 1] : top);
        }
        m.visitLabel(end);
        m.visitTypeInsn(Opcodes.NEW, "java/lang/StringBuilder"); // Something for OutsideUses to look for.
        m.visitInsn(Opcodes.DUP);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append",
                "(Ljava/lang/Object;)Ljava/lang/StringBuilder;", false);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(3, 2 + locals);
        return m;
    }
}
