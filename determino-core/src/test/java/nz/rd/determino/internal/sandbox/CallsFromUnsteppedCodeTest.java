package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import nz.rd.determino.Option;
import nz.rd.determino.Treatment;
import nz.rd.determino.internal.scope.Scope;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * A library whose code isn't stepped inside ({@code steps=AT_CALLS}) meets the same world as the program: each call of
 * the JDK's that the run answers itself, or refuses, it answers or refuses from there too.
 */
class CallsFromUnsteppedCodeTest {
    private static final String CALLER = "generated/Caller";

    /** Every public method and constructor of the JDK's public classes, called from code stepped inside and from code not. */
    @Test
    void whatTheRunAnswersItAnswersThereToo() throws Exception {
        Set<String> through = new TreeSet<>();
        int calls = 0;
        for (Class<?> c : classes()) {
            List<Executable> called = called(c);
            if (called.isEmpty()) {
                continue;
            }
            calls += called.size();
            byte[] caller = caller(c, called);
            Set<String> stepped = left(caller, Rewriting.NONE);
            Set<String> unstepped = left(
                    caller,
                    Rewriting.NONE.withTreatments(List.of(new Rewriting.TreatmentRule(
                            Option.STEPS, Scope.classes("generated.Caller", "steps"), Treatment.Steps.AT_CALLS))));
            unstepped.removeAll(stepped);
            through.addAll(unstepped);
        }
        assertEquals(Set.of(), through);
        assertTrue(calls > 50_000, calls + " calls");
    }

    /** The calls that are still the JDK's own in the rewritten class, by method. */
    private static Set<String> left(byte[] caller, Rewriting rewriting) {
        ClassLoader source = new ClassLoader(CallsFromUnsteppedCodeTest.class.getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                return name.equals(CALLER + ".class")
                        ? new ByteArrayInputStream(caller)
                        : super.getResourceAsStream(name);
            }
        };
        ClassNode cn = new ClassNode();
        Program program = new Program(source, rewriting);
        assertEquals(rewriting == Rewriting.NONE, program.view(CALLER).steppedInside());
        new ClassReader(program.guestClass(CALLER.replace('/', '.'))).accept(cn, 0);
        Set<String> left = new HashSet<>();
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof MethodInsnNode call && !call.owner.startsWith("nz/rd/determino/")) {
                    left.add(call.owner + "." + call.name + call.desc);
                }
            }
        }
        return left;
    }

    /** A class that calls each, with nulls and zeroes: to be rewritten, not run. */
    private static byte[] caller(Class<?> c, List<Executable> called) {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, CALLER, null, "java/lang/Object", null);
        Type owner = Type.getType(c);
        int n = 0;
        for (Executable e : called) {
            var name = new org.objectweb.asm.commons.Method("call" + n++, "()V");
            GeneratorAdapter g =
                    new GeneratorAdapter(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, null, null, w);
            g.visitCode();
            if (e instanceof Constructor<?>) {
                g.newInstance(owner);
                g.dup();
            } else if (!Modifier.isStatic(e.getModifiers())) {
                g.visitInsn(Opcodes.ACONST_NULL);
                g.checkCast(owner);
            }
            for (Class<?> p : e.getParameterTypes()) {
                switch (Type.getType(p).getSort()) {
                    case Type.LONG -> g.push(0L);
                    case Type.FLOAT -> g.push(0f);
                    case Type.DOUBLE -> g.push(0d);
                    case Type.OBJECT, Type.ARRAY -> {
                        g.visitInsn(Opcodes.ACONST_NULL);
                        g.checkCast(Type.getType(p));
                    }
                    default -> g.push(0);
                }
            }
            if (e instanceof Constructor<?> made) {
                g.invokeConstructor(owner, new org.objectweb.asm.commons.Method("<init>", Type.getConstructorDescriptor(made)));
                g.pop();
            } else {
                Method m = (Method) e;
                var as = new org.objectweb.asm.commons.Method(m.getName(), Type.getMethodDescriptor(m));
                if (Modifier.isStatic(m.getModifiers())) {
                    g.visitMethodInsn(Opcodes.INVOKESTATIC, owner.getInternalName(), as.getName(), as.getDescriptor(), c.isInterface());
                } else if (c.isInterface()) {
                    g.invokeInterface(owner, as);
                } else {
                    g.invokeVirtual(owner, as);
                }
                switch (Type.getType(m.getReturnType()).getSize()) {
                    case 1 -> g.pop();
                    case 2 -> g.pop2();
                    default -> {}
                }
            }
            g.returnValue();
            g.endMethod();
        }
        w.visitEnd();
        return w.toByteArray();
    }

    private static List<Executable> called(Class<?> c) {
        List<Executable> out = new ArrayList<>();
        for (Method m : c.getMethods()) {
            if (!m.isBridge() && (m.getDeclaringClass() != Object.class || c == Object.class)) {
                out.add(m);
            }
        }
        if (!Modifier.isAbstract(c.getModifiers())) {
            out.addAll(List.of(c.getConstructors()));
        }
        return out;
    }

    /** The public classes of the packages that the JDK exports to everyone. */
    private static List<Class<?>> classes() throws Exception {
        List<Class<?>> out = new ArrayList<>();
        for (Module module : ModuleLayer.boot().modules()) {
            if (!module.getName().startsWith("java.") || module.getClassLoader() != null) {
                continue;
            }
            for (String p : module.getPackages()) {
                if (!module.isExported(p)) {
                    continue;
                }
                Path dir = FileSystems.getFileSystem(URI.create("jrt:/"))
                        .getPath("modules", module.getName(), p.replace('.', '/'));
                try (Stream<Path> files = Files.list(dir)) {
                    for (Path f : (Iterable<Path>) files.sorted()::iterator) {
                        String name = f.getFileName().toString();
                        if (name.endsWith(".class") && !name.equals("package-info.class")) {
                            Class<?> c = Class.forName(p + "." + name.substring(0, name.length() - 6), false, ClassLoader.getPlatformClassLoader());
                            if (isPublic(c)) {
                                out.add(c);
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    private static boolean isPublic(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getDeclaringClass()) {
            if (!Modifier.isPublic(k.getModifiers())) {
                return false;
            }
        }
        return true;
    }
}
