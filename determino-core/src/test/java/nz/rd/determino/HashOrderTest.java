package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What the host would make different in every run, made the same: identity hashes, random seeds, thread names,
 * a timer's thread. A salt changes hashes and seeds, deterministically.
 */
@Tag("reproducer")
class HashOrderTest {
    @Test
    void identityHashesReplayAndASaltReordersThem() {
        Scenario s = Scenario.of(examples.HashOrders.class, "objects");
        String first = s.run(Oracle.usual()).label();
        for (int i = 0; i < 5; i++) {
            assertEquals(first, s.run(Oracle.usual()).label(), "the same order in every run");
        }
        Set<String> orders = new TreeSet<>();
        for (long salt = 0; salt < 10; salt++) {
            String o = s.hashSalt(salt).run(Oracle.usual()).label();
            assertEquals(o, s.hashSalt(salt).run(Oracle.usual()).label(), "a salt's order replays");
            orders.add(o);
        }
        assertTrue(orders.size() > 3, orders.toString());
    }

    /** Where a copy of the JDK's that isn't stepped inside asks for an identity hash itself, it is the sandbox's too. */
    @Test
    void mapsThatGoByIdentityReplay() {
        for (String method : new String[] {"identities", "collisions"}) {
            Scenario s = Scenario.of(examples.HashOrders.class, method);
            String first = s.run(Oracle.usual()).toString();
            for (int i = 0; i < 5; i++) {
                assertEquals(first, s.run(Oracle.usual()).toString(), "the same order in every run");
            }
        }
    }

    /**
     * {@code super.hashCode()} named on a JDK superclass that inherits Object's (javac names Object; other compilers
     * the superclass): the identity hash, the sandbox's.
     */
    @Test
    void superHashCodeNamedOnAJdkSuperclassIsTheIdentityHash() {
        org.objectweb.asm.ClassWriter w = new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_FRAMES | org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
        w.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC, "examples/DefinedSuperHash$Err", null, "java/lang/RuntimeException", null);
        org.objectweb.asm.MethodVisitor init = w.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        init.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL, "java/lang/RuntimeException", "<init>", "()V", false);
        init.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        init.visitMaxs(0, 0);
        org.objectweb.asm.MethodVisitor hash = w.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "hashCode", "()I", null, null);
        hash.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        hash.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL, "java/lang/RuntimeException", "hashCode", "()I", false);
        hash.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
        hash.visitMaxs(0, 0);
        w.visitEnd();
        String bytes = java.util.Base64.getEncoder().encodeToString(w.toByteArray());
        assertEquals("true", Scenario.main(examples.DefinedSuperHash.class, bytes).run(Oracle.usual()).label());
    }

    @Test
    void randomnessThreadNamesAndTimersAreTheRunsOwn() {
        Scenario s = Scenario.of(examples.jdk.Chance.class, "draw");
        String first = s.run(Oracle.usual()).label();
        assertTrue(first.endsWith("| Thread-0 Thread-1 | fired at 100 ms"), first);
        for (int i = 0; i < 3; i++) {
            assertEquals(first, s.run(Oracle.usual()).label());
        }
        String salted = s.hashSalt(7).run(Oracle.usual()).label();
        assertTrue(!salted.equals(first) && salted.equals(s.hashSalt(7).run(Oracle.usual()).label()), salted);
    }

    @Test
    void hashCodeOnNullThrowsAndObjectsHashCodeIsZero() {
        // Was: the hook answered 0 for null, so ConcurrentHashMap.get(null) returned null (JSR-166 TCK).
        String expected = "Objects.hashCode=0 hashCode threw get threw";
        assertEquals(expected, Scenario.main(examples.NullHash.class).run(Oracle.usual()).label());
        assertEquals(expected, Scenario.main(examples.NullHash.class).treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).run(Oracle.usual()).label());
    }

    /** A record's own hash is of its components' hashes: the run's for an enum constant, a class or a plain object. */
    @Test
    void aRecordsHashIsTheSameInEveryRun() {
        Scenario s = Scenario.of(examples.env.RecordHashes.class, "identities");
        String first = s.run(Oracle.usual()).label();
        assertTrue(first.endsWith(" true"), first);
        assertEquals(first, s.run(Oracle.usual()).label());
        assertEquals(
                examples.env.RecordHashes.plain(),
                Scenario.of(examples.env.RecordHashes.class, "plain")
                        .run(Oracle.usual())
                        .label(),
                "of the rest, as on a JVM");
    }
}
