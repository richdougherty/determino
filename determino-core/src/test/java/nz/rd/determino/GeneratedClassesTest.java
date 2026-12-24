package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.DefinedClass;
import examples.HiddenTypes;
import examples.generated.Generated;
import examples.generated.Libraries;
import java.util.Base64;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Code made at run time: lambdas and method references, {@code Proxy}, classes defined from bytes
 * ({@code Lookup.defineHiddenClass} and {@code defineClass}, a class loader's {@code defineClass}), ByteBuddy's and
 * Mockito's. Each runs a racy increment on two threads; a run that sees the race loses an update.
 */
class GeneratedClassesTest {

    private static Scenario scenario(Class<?> c, String method, MemoryModel model) {
        // The class files the examples define again are read as resources; Mockito locks with the JDK's locks.
        Scenario s = Scenario.of(c, method).memoryModel(model);
        return c == Libraries.class ? s.treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY) : s;
    }

    private static Set<String> outcomes(Class<?> c, String method, MemoryModel model, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = scenario(c, method, model).run(Oracle.random(seed, 0.3));
            seen.add(o.kind() == Outcome.Kind.FINISHED ? o.label() : o.kind() + ": " + o.label());
        }
        return seen;
    }

    /** Some run loses an update ("1"), and some doesn't ("2"), and nothing else happens: the race is seen. */
    private static void racy(Class<?> c, String method) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < 200 && seen.size() < 2; seed++) {
            Outcome o = scenario(c, method, MemoryModel.SEQUENTIAL).run(Oracle.random(seed, 0.5));
            seen.add(o.kind() == Outcome.Kind.FINISHED ? o.label() : o.kind() + ": " + o.label());
        }
        assertEquals(Set.of("1", "2"), seen, method);
    }

    /**
     * {@code iconst_2; putstatic b:Z}: the JVM narrows a boolean store to its low bit, so the field is false. javac
     * never emits it; other bytecode producers can.
     */
    @Test
    void aBooleanFieldStoreKeepsTheLowBit() {
        org.objectweb.asm.ClassWriter w = new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_FRAMES | org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
        w.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC, "examples/DefinedClass$Flag", null, "java/lang/Object", null);
        w.visitField(org.objectweb.asm.Opcodes.ACC_STATIC, "b", "Z", null, null).visitEnd();
        org.objectweb.asm.MethodVisitor run = w.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC, "run", "()Ljava/lang/String;", null, null);
        run.visitInsn(org.objectweb.asm.Opcodes.ICONST_2);
        run.visitFieldInsn(org.objectweb.asm.Opcodes.PUTSTATIC, "examples/DefinedClass$Flag", "b", "Z");
        run.visitFieldInsn(org.objectweb.asm.Opcodes.GETSTATIC, "examples/DefinedClass$Flag", "b", "Z");
        run.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(Z)Ljava/lang/String;", false);
        run.visitInsn(org.objectweb.asm.Opcodes.ARETURN);
        run.visitMaxs(0, 0);
        w.visitEnd();
        String bytes = java.util.Base64.getEncoder().encodeToString(w.toByteArray());
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals("false", Scenario.main(examples.DefinedClass.class, bytes).memoryModel(m).run(Oracle.usual()).label(), m.name());
        }
    }

    /**
     * A class file from before Java 5, as in reflectasm's jar, can't hold a class as a constant, and the hooks' calls do
     * hold some: a static synchronized method's, that of a Thread's {@code super.start()}. It failed with a VerifyError.
     */
    @ParameterizedTest
    @ValueSource(ints = {Opcodes.V1_1, Opcodes.V1_4, Opcodes.V1_5, Opcodes.V1_6})
    @Tag("reproducer")
    void aClassFileOfAnyAge(int version) {
        String name = "examples/DefinedClass$Old";
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        w.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, "java/lang/Thread", null);
        w.visitField(Opcodes.ACC_STATIC, "n", "I", null, null).visitEnd();
        MethodVisitor init = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Thread", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        MethodVisitor start = w.visitMethod(Opcodes.ACC_PUBLIC, "start", "()V", null, null);
        start.visitVarInsn(Opcodes.ALOAD, 0);
        start.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Thread", "start", "()V", false);
        start.visitInsn(Opcodes.RETURN);
        start.visitMaxs(0, 0);
        MethodVisitor body = w.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        body.visitMethodInsn(Opcodes.INVOKESTATIC, name, "add", "()V", false);
        body.visitInsn(Opcodes.RETURN);
        body.visitMaxs(0, 0);
        MethodVisitor add =
                w.visitMethod(Opcodes.ACC_STATIC | Opcodes.ACC_SYNCHRONIZED, "add", "()V", null, null);
        add.visitFieldInsn(Opcodes.GETSTATIC, name, "n", "I");
        add.visitInsn(Opcodes.ICONST_5);
        add.visitInsn(Opcodes.IADD);
        add.visitFieldInsn(Opcodes.PUTSTATIC, name, "n", "I");
        add.visitInsn(Opcodes.RETURN);
        add.visitMaxs(0, 0);
        MethodVisitor main = w.visitMethod(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "go", "()Ljava/lang/String;", null, null);
        main.visitTypeInsn(Opcodes.NEW, name);
        main.visitInsn(Opcodes.DUP);
        main.visitMethodInsn(Opcodes.INVOKESPECIAL, name, "<init>", "()V", false);
        main.visitVarInsn(Opcodes.ASTORE, 0);
        main.visitVarInsn(Opcodes.ALOAD, 0);
        main.visitMethodInsn(Opcodes.INVOKEVIRTUAL, name, "start", "()V", false);
        main.visitVarInsn(Opcodes.ALOAD, 0);
        main.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Thread", "join", "()V", false);
        main.visitFieldInsn(Opcodes.GETSTATIC, name, "n", "I");
        main.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(I)Ljava/lang/String;", false);
        main.visitInsn(Opcodes.ARETURN);
        main.visitMaxs(0, 0);
        w.visitEnd();
        String bytes = Base64.getEncoder().encodeToString(w.toByteArray());
        assertEquals("5", Scenario.main(DefinedClass.class, bytes, "go").run(Oracle.usual()).label());
    }

    /**
     * A class file from before Java 7 can't have a call that it links itself, as Netty's NioDatagramChannel got where it asks a
     * multicast group's key for its network interface: a ClassFormatError. One of Java 6's becomes one of Java 7's; an
     * older one still runs, up to such a call.
     */
    @ParameterizedTest
    @ValueSource(ints = {Opcodes.V1_4, Opcodes.V1_6, Opcodes.V1_7})
    @Tag("reproducer")
    void anOldClassFileThatIsGivenAClassOfTheRuns(int version) {
        String name = "examples/DefinedClass$OldNet";
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        w.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, "java/lang/Object", null);
        MethodVisitor of = w.visitMethod(
                Opcodes.ACC_STATIC, "of", "(Ljava/nio/channels/MembershipKey;)Ljava/net/NetworkInterface;", null, null);
        of.visitVarInsn(Opcodes.ALOAD, 0);
        org.objectweb.asm.Label none = new org.objectweb.asm.Label();
        of.visitJumpInsn(Opcodes.IFNULL, none);
        of.visitVarInsn(Opcodes.ALOAD, 0);
        of.visitMethodInsn(
                Opcodes.INVOKEVIRTUAL,
                "java/nio/channels/MembershipKey",
                "networkInterface",
                "()Ljava/net/NetworkInterface;",
                false);
        of.visitInsn(Opcodes.ARETURN);
        of.visitLabel(none);
        of.visitInsn(Opcodes.ACONST_NULL);
        of.visitInsn(Opcodes.ARETURN);
        of.visitMaxs(0, 0);
        MethodVisitor go =
                w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "go", "()Ljava/lang/String;", null, null);
        go.visitInsn(Opcodes.ACONST_NULL);
        go.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                name,
                "of",
                "(Ljava/nio/channels/MembershipKey;)Ljava/net/NetworkInterface;",
                false);
        go.visitMethodInsn(
                Opcodes.INVOKESTATIC, "java/lang/String", "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;", false);
        go.visitInsn(Opcodes.ARETURN);
        go.visitMaxs(0, 0);
        w.visitEnd();
        String bytes = Base64.getEncoder().encodeToString(w.toByteArray());
        assertEquals("null", Scenario.main(DefinedClass.class, bytes, "go").run(Oracle.usual()).label());
    }

    /** A regression (c3p0's IllegalAccessError): reads of a field whose type the reader can't name. */
    @Test
    void hiddenTypesUnderEveryModel() {
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals("square,square", Scenario.of(HiddenTypes.class, "main0").memoryModel(m).run(Oracle.usual()).label(), m.name());
        }
    }

    /** Kotlin's standard library is made so: a call of it, or a use of a static field, was an IllegalAccessError. */
    @Test
    @Tag("reproducer")
    void staticMembersOfASuperclassTheCallerCantName() {
        for (MemoryModel m : MemoryModel.values()) {
            for (boolean fieldFirst : new boolean[] {false, true}) {
                assertEquals(
                        fieldFirst ? "FunctionParts 5 16" : "FunctionParts 6 17",
                        Scenario.of(HiddenTypes.class, "inherited", fieldFirst).memoryModel(m).run(Oracle.usual()).label(),
                        m.name());
            }
        }
    }

    /**
     * A read of a field or an element whose type is a class that the reader can't name is a read like any other. It was
     * the JVM's own, unseen: no switch at it, and a thread could miss its own write, waiting in its buffer.
     */
    @Test
    @Tag("reproducer")
    void aFieldOfAClassTheReaderCantNameIsRead() {
        for (MemoryModel m : MemoryModel.values()) {
            Scenario own = Scenario.of(HiddenTypes.class, "own").memoryModel(m);
            assertEquals("part, part", own.run(Oracle.usual()).label(), m.name());
            assertEquals("part, part", own.run(new Script()).label(), m.name());
            Scenario another = scenario(HiddenTypes.class, "ownInAnotherLoader", m);
            assertEquals("part, part", another.run(Oracle.usual()).label(), m.name());
        }
        for (boolean element : new boolean[] {false, true}) {
            Scenario race = Scenario.of(HiddenTypes.class, "race", element);
            assertEquals(Set.of("00", "01", "11"), race(race, MemoryModel.SEQUENTIAL), "element " + element);
            assertEquals(Set.of("00", "01", "10", "11"), race(race, MemoryModel.JMM), "element " + element);
        }
    }

    private static Set<String> race(Scenario s, MemoryModel m) {
        return s.memoryModel(m).explore(2, Reduction.NEEDED_DEPARTURES, 5_000).outcomes().keySet();
    }

    @Test
    void lambdasAndMethodReferences() {
        racy(Generated.class, "lambda");
        racy(Generated.class, "methodReference");
    }

    @Test
    void proxies() {
        racy(Generated.class, "proxy");
    }

    @Test
    void hiddenClasses() {
        racy(Generated.class, "hidden");
        assertEquals(Set.of("2"), outcomes(Generated.class, "hiddenSync", MemoryModel.SEQUENTIAL, 20));
        for (MemoryModel m : MemoryModel.values()) {
            Set<String> seen = outcomes(Generated.class, "hidden", m, 10);
            assertTrue(Set.of("1", "2").containsAll(seen), m + ": " + seen);
            assertEquals(Set.of("2"), outcomes(Generated.class, "hiddenSync", m, 10), m.name());
        }
    }

    @Test
    void lookupDefineClass() {
        racy(Generated.class, "lookupDefine");
        racy(Generated.class, "reflectiveLookupDefine");
        racy(Generated.class, "methodHandleLookupDefine");
    }

    @Test
    void classLoaderDefineClass() {
        racy(Generated.class, "loaderDefine");
        racy(Generated.class, "loaderDefineSlice");
        racy(Generated.class, "loaderDefineBuffer");
        assertEquals(Set.of("2"), outcomes(Generated.class, "loaderDefineSync", MemoryModel.SEQUENTIAL, 20));
    }

    @Test
    void byteBuddy() {
        racy(Libraries.class, "byteBuddyWrapper");
        racy(Libraries.class, "byteBuddyLookup");
    }

    /**
     * Mockito (4, its subclass mock maker) runs inside: the classes it generates are defined through ByteBuddy, and
     * rewritten. A mock's own code only dispatches to Mockito's and the program's, so the race in a spy's real method
     * or a mock's answer is the program's own code's, seen either way; behind Mockito's many steps a random schedule
     * rarely splits it, so only how the runs end is checked (a lost update was seen before and after the change).
     */
    @Test
    void mockito() {
        for (String method : new String[] {"mockitoSpy", "mockitoAnswer"}) {
            Set<String> seen = outcomes(Libraries.class, method, MemoryModel.SEQUENTIAL, 4);
            assertTrue(Set.of("1", "2").containsAll(seen) && seen.contains("2"), method + ": " + seen);
        }
    }

    /** A method reference whose declaring class has a surrogate (Hashtable) and whose receiver's class is not (Properties). */
    @Test
    void aMethodReferenceToAnInheritedMethodOfASurrogateClass() {
        assertEquals("11", Scenario.of(examples.Functions.class, "inheritedMethodRef").run(Oracle.usual()).label());
    }

    /**
     * Classes that a class loader of the program's own defines are initialised as any others are, each loader's apart.
     * Their static initialisers never ran, so their statics stayed null: JavaScript that Rhino had compiled got null for
     * every constant.
     */
    @Test
    @Tag("reproducer")
    void classesFromALoaderOfTheProgramsOwn() {
        for (MemoryModel m : MemoryModel.values()) {
            assertEquals(
                    "5 named 2 1, 5 named 2 2; 5 named 2 1, 5 named 2 2; 5 named 2 1, 5 named 2 2; 3",
                    scenario(examples.OwnLoader.class, "each", m).run(Oracle.usual()).label(),
                    m.name());
            assertEquals(
                    "ExceptionInInitializerError NoClassDefFoundError",
                    scenario(examples.OwnLoader.class, "broken", m).run(Oracle.usual()).label(),
                    m.name());
        }
    }

    /** A Spring test on the JVM before, say, has left its generated classes in the class path's loader: a run has its own. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void oneTheProgramGeneratedOnTheJvmBeforeIsNotFoundInARun() throws Exception {
        assertEquals("none yet", examples.jdk.DefinesAClass.once());
        assertEquals("found Generated", examples.jdk.DefinesAClass.once());
        for (int run = 0; run < 2; run++) {
            assertEquals(
                    "none yet",
                    Scenario.of(examples.jdk.DefinesAClass.class, "once").run(nz.rd.determino.run.Oracle.usual()).label());
        }
    }
}
