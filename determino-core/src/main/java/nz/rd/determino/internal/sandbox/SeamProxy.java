package nz.rd.determino.internal.sandbox;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * A value crossing a seam as the other side's interfaces ({@link SeamsRt}): each call made by its handler, as a
 * {@link java.lang.reflect.Proxy}'s is. Its classes are made here, not by {@code Proxy}, so that a class's name comes
 * from its interfaces and not from how many proxies the JVM made before: the same on every JVM. Each is defined once
 * in the run's loader, which can name the run's copies and the host's interfaces alike.
 */
public abstract class SeamProxy {
    private static final String SELF = Type.getInternalName(SeamProxy.class);
    private static final String CALL = "(I[Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String INIT = "(Ljava/lang/reflect/InvocationHandler;[Ljava/lang/reflect/Method;)V";
    private static final Method EQUALS, HASH_CODE, TO_STRING;

    static {
        try {
            EQUALS = Object.class.getMethod("equals", Object.class);
            HASH_CODE = Object.class.getMethod("hashCode");
            TO_STRING = Object.class.getMethod("toString");
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    final InvocationHandler handler;
    private final Method[] methods;

    protected SeamProxy(InvocationHandler handler, Method[] methods) {
        this.handler = handler;
        this.methods = methods;
    }

    /** The handler's answer to the call of {@code methods[i]} with {@code args}: what a generated method returns. */
    protected final Object call(int i, Object[] args) throws Throwable {
        return handler.invoke(this, methods[i], args);
    }

    @Override
    public final boolean equals(Object o) {
        return (Boolean) object(EQUALS, new Object[] {o});
    }

    @Override
    public final int hashCode() {
        return (Integer) object(HASH_CODE, null);
    }

    @Override
    public final String toString() {
        return (String) object(TO_STRING, null);
    }

    /** What serialization writes: the value this stands for, not a class of the sandbox's. */
    protected final Object writeReplace() {
        return SeamsRt.crossedValue(this);
    }

    private Object object(Method m, Object[] args) {
        try {
            return handler.invoke(this, m, args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new java.lang.reflect.UndeclaredThrowableException(t);
        }
    }

    /** How to make a proxy of one set of interfaces: its class's constructor, and the methods it hands its handler. */
    record Maker(java.lang.reflect.Constructor<?> constructor, Method[] methods) {
        SeamProxy make(InvocationHandler h) {
            try {
                return (SeamProxy) constructor.newInstance(h, methods);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The maker of proxies of {@code interfaces} (each public), in {@code loader}: defined the first time it is asked. */
    static Maker maker(Program.Loader loader, List<Class<?>> interfaces) {
        return loader.seamProxies.computeIfAbsent(interfaces, k -> define(loader, interfaces));
    }

    private static Maker define(Program.Loader loader, List<Class<?>> interfaces) {
        Map<String, Method> methods = new LinkedHashMap<>();
        for (Class<?> i : interfaces) {
            for (Method m : i.getMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) && !isObjectMethod(m)) {
                    methods.putIfAbsent(m.getName() + descriptor(m), m);
                }
            }
        }
        StringBuilder key = new StringBuilder();
        for (Class<?> i : interfaces) {
            key.append(Program.definedName(i)).append(',');
        }
        String name = SELF + "$" + Long.toHexString(fnv(key.toString()));
        List<Method> ordered = new ArrayList<>(methods.values());
        Class<?> c = loader.defineOwn(name.replace('/', '.'), () -> bytes(name, interfaces, ordered));
        try {
            return new Maker(c.getConstructor(InvocationHandler.class, Method[].class), ordered.toArray(new Method[0]));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean isObjectMethod(Method m) {
        return m.getName().equals("equals") && m.getParameterCount() == 1 && m.getParameterTypes()[0] == Object.class
                || (m.getName().equals("hashCode") || m.getName().equals("toString")) && m.getParameterCount() == 0;
    }

    /** 64-bit FNV-1a: a name the same on every JVM. */
    private static long fnv(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h = (h ^ s.charAt(i)) * 0x100000001b3L;
        }
        return h;
    }

    private static byte[] bytes(String name, List<Class<?>> interfaces, List<Method> methods) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        String[] names = interfaces.stream().map(SeamProxy::internal).toArray(String[]::new);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, name, null, SELF, names);
        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", INIT, null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 1);
        init.visitVarInsn(Opcodes.ALOAD, 2);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, SELF, "<init>", INIT, false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        for (int i = 0; i < methods.size(); i++) {
            Method m = methods.get(i);
            MethodVisitor mv =
                    cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, m.getName(), descriptor(m), null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitLdcInsn(i);
            Class<?>[] params = m.getParameterTypes();
            mv.visitLdcInsn(params.length);
            mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
            int slot = 1;
            for (int p = 0; p < params.length; p++) {
                Type t = Type.getType(params[p]);
                mv.visitInsn(Opcodes.DUP);
                mv.visitLdcInsn(p);
                mv.visitVarInsn(t.getOpcode(Opcodes.ILOAD), slot);
                slot += t.getSize();
                if (params[p].isPrimitive()) {
                    Type box = Type.getType(java.lang.invoke.MethodType.methodType(params[p])
                            .wrap()
                            .returnType());
                    mv.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            box.getInternalName(),
                            "valueOf",
                            "(" + t.getDescriptor() + ")" + box.getDescriptor(),
                            false);
                }
                mv.visitInsn(Opcodes.AASTORE);
            }
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELF, "call", CALL, false);
            Class<?> ret = m.getReturnType();
            if (ret == void.class) {
                mv.visitInsn(Opcodes.POP);
                mv.visitInsn(Opcodes.RETURN);
            } else if (ret.isPrimitive()) {
                Type t = Type.getType(ret);
                Type box = Type.getType(
                        java.lang.invoke.MethodType.methodType(ret).wrap().returnType());
                mv.visitTypeInsn(Opcodes.CHECKCAST, box.getInternalName());
                mv.visitMethodInsn(
                        Opcodes.INVOKEVIRTUAL, box.getInternalName(), ret.getName() + "Value", "()" + t, false);
                mv.visitInsn(t.getOpcode(Opcodes.IRETURN));
            } else {
                mv.visitTypeInsn(Opcodes.CHECKCAST, internal(ret));
                mv.visitInsn(Opcodes.ARETURN);
            }
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** {@code m}'s descriptor as its class was defined: a copy by its surrogate name, as the run's loader links it. */
    private static String descriptor(Method m) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) {
            sb.append(descriptor(p));
        }
        return sb.append(')').append(descriptor(m.getReturnType())).toString();
    }

    private static String descriptor(Class<?> c) {
        return c.isPrimitive() ? Type.getDescriptor(c) : c.isArray() ? internal(c) : "L" + internal(c) + ";";
    }

    private static String internal(Class<?> c) {
        return c.isArray()
                ? "[" + descriptor(c.getComponentType())
                : Program.definedName(c).replace('.', '/');
    }
}
