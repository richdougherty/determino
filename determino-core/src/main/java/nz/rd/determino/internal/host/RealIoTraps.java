package nz.rd.determino.internal.host;

import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import nz.rd.determino.RealIo;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Puts a call to {@code HostBridge.realIo(kind, name)} in front of every call, in the JDK, to a native method that
 * touches the outside world ({@link RealIo.Kind#trapped}). Part of the host agent. The JDK's natives are almost
 * all private or package-private, so their callers are in their own package, or in another that has some too ({@code
 * sun.management}'s, called through {@code VMManagement}): those packages are scanned once (from {@code jrt:/}) for the
 * classes that call one, and only those are rewritten.
 */
final class RealIoTraps implements ClassFileTransformer {
    static final String BRIDGE = "nz/rd/determino/internal/hostbridge/HostBridge";

    /** Trapped natives by owner.name+desc; and by package + name+desc, for calls through an interface or subclass. */
    private final Map<String, RealIo.Kind> byKey = new HashMap<>();

    private final Map<String, String> byPackageAndName = new HashMap<>();
    /** Classes (internal names) that call a trapped native. */
    private final Set<String> callers = new HashSet<>();

    /** Packages that call another package's natives (found by scanning the whole JDK). */
    private static final List<String> EXTRA_PACKAGES = List.of("jdk/nio", "sun/security/pkcs11");

    RealIoTraps() throws IOException {
        Set<String> packages = new HashSet<>(EXTRA_PACKAGES);
        for (Map.Entry<String, RealIo.Kind> e : JdkNatives.listed().entrySet()) {
            if (!e.getValue().trapped) {
                continue;
            }
            String key = e.getKey();
            byKey.put(key, e.getValue());
            int dot = key.indexOf('.');
            String owner = key.substring(0, dot);
            String pkg = owner.substring(0, owner.lastIndexOf('/'));
            packages.add(pkg);
            byPackageAndName.putIfAbsent(pkg + " " + key.substring(dot + 1), key);
        }
        FileSystem fs = FileSystems.getFileSystem(URI.create("jrt:/"));
        try (Stream<Path> modules = Files.list(fs.getPath("/modules"))) {
            for (Path m : (Iterable<Path>) modules::iterator) {
                for (String pkg : packages) {
                    Path dir = m.resolve(pkg);
                    if (!Files.isDirectory(dir)) {
                        continue;
                    }
                    try (Stream<Path> files = Files.list(dir)) {
                        for (Path p : (Iterable<Path>) files::iterator) {
                            if (p.toString().endsWith(".class")) {
                                byte[] bytes = Files.readAllBytes(p);
                                if (rewrite(bytes) != null) {
                                    callers.add(pkg + "/"
                                            + p.getFileName().toString().replace(".class", ""));
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Rewrites the classes already loaded that call a trapped native. */
    void retransformLoaded(Instrumentation inst) throws Exception {
        List<Class<?>> loaded = new ArrayList<>();
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (callers.contains(c.getName().replace('.', '/')) && inst.isModifiableClass(c)) {
                loaded.add(c);
            }
        }
        // The callers' modules must read the bridge's (the boot loader's unnamed module).
        Module bridge = Class.forName(BRIDGE.replace('/', '.'), true, null).getModule();
        Set<Module> modules = new HashSet<>();
        for (Class<?> c : loaded) {
            modules.add(c.getModule());
        }
        for (String name : List.of(
                "java.base",
                "jdk.net",
                "jdk.sctp",
                "java.prefs",
                "java.management",
                "jdk.management",
                "jdk.attach",
                "java.security.jgss",
                "jdk.crypto.cryptoki",
                "java.smartcardio",
                "jdk.security.auth",
                "jdk.management.agent")) {
            ModuleLayer.boot().findModule(name).ifPresent(modules::add);
        }
        for (Module m : modules) {
            if (m.isNamed() && !m.canRead(bridge)) {
                inst.redefineModule(m, Set.of(bridge), Map.of(), Map.of(), Set.of(), Map.of());
            }
        }
        // One by one: a class the JVM refuses to retransform must not cost the checks in the others, and its name
        // is the one thing worth saying.
        for (Class<?> c : loaded) {
            try {
                inst.retransformClasses(c);
            } catch (VerifyError e) {
                System.err.println(
                        "determino: host agent could not put real I/O checks into " + c.getName() + ": " + e);
            }
        }
    }

    int callerCount() {
        return callers.size();
    }

    @Override
    public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> redefined,
            ProtectionDomain domain,
            byte[] bytes) {
        if (className == null || !callers.contains(className)) {
            return null;
        }
        try {
            return rewrite(bytes);
        } catch (Throwable t) {
            System.err.println("determino: host agent could not put real I/O checks into " + className + ": " + t);
            return null;
        }
    }

    /** The class with a check in front of each call to a trapped native, or null if it has none. */
    byte[] rewrite(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        boolean[] changed = new boolean[1];
        reader.accept(
                new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(
                            int access, String name, String desc, String sig, String[] exceptions) {
                        return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, desc, sig, exceptions)) {
                            @Override
                            public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                                String key = owner + "." + n + d;
                                RealIo.Kind kind = byKey.get(key);
                                if (kind == null && op != Opcodes.INVOKESTATIC && op != Opcodes.INVOKESPECIAL) {
                                    String of = owner.substring(0, Math.max(0, owner.lastIndexOf('/')));
                                    String same = byPackageAndName.get(of + " " + n + d);
                                    kind = same == null ? null : byKey.get(same);
                                    if (kind != null) {
                                        key = same;
                                    }
                                }
                                if (kind != null) {
                                    changed[0] = true;
                                    super.visitLdcInsn(kind.name());
                                    super.visitLdcInsn(
                                            key.substring(0, key.indexOf('(')).replace('/', '.'));
                                    super.visitMethodInsn(
                                            Opcodes.INVOKESTATIC,
                                            BRIDGE,
                                            "realIo",
                                            "(Ljava/lang/String;Ljava/lang/String;)V",
                                            false);
                                }
                                super.visitMethodInsn(op, owner, n, d, itf);
                            }
                        };
                    }
                },
                0);
        return changed[0] ? writer.toByteArray() : null;
    }
}
