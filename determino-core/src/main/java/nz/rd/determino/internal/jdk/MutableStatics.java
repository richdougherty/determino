package nz.rd.determino.internal.jdk;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * The static state of a JDK class that may change once the class is initialised: what a STATELESS class (the host's,
 * shared by every run) must not have, or one run could see what another left there.
 *
 * <p>Read from the class files of the class's package, as written: a static field is mutable if code other than its
 * class's initialiser writes it; an array or a collection, map, atomic or builder in one, if code other than the
 * initialiser writes its elements, calls a method on it that changes it ({@code put}, {@code add}, {@code set}...), or
 * lets it go (returns it, stores it elsewhere, passes it to a method that isn't known only to read it), anywhere in
 * the package (a private field's nest is in it). A public or protected one, if it isn't final or it holds such an
 * object, since any code may change it. Never one: an empty array or an immutable collection the initialiser made
 * ({@code List.of}), an enum's {@code $VALUES} (which {@code values()} clones). Not seen: a write through reflection,
 * {@code Unsafe} or a {@code VarHandle}; the state of an object of another kind a static final holds (a cache class of
 * the JDK's own).
 */
public final class MutableStatics {
    private MutableStatics() {}

    /** Field types whose objects a method call may change. */
    private static final Set<String> MUTABLE_TYPES =
            Set.of("java/lang/StringBuilder", "java/lang/StringBuffer", "java/lang/ThreadLocal", "java/util/BitSet");

    /** Method names that change a collection, a map, an atomic or a builder. */
    private static final Set<String> CHANGES = Set.of(
            "add",
            "addAll",
            "addFirst",
            "addLast",
            "offer",
            "push",
            "pop",
            "poll",
            "remove",
            "removeAll",
            "removeIf",
            "retainAll",
            "clear",
            "set",
            "put",
            "putAll",
            "putIfAbsent",
            "compute",
            "computeIfAbsent",
            "computeIfPresent",
            "merge",
            "replace",
            "replaceAll",
            "sort",
            "append",
            "insert",
            "delete",
            "deleteCharAt",
            "setLength",
            "setCharAt",
            "reverse",
            "lazySet",
            "setPlain",
            "setOpaque",
            "setRelease",
            "compareAndSet",
            "weakCompareAndSet",
            "weakCompareAndSetPlain",
            "weakCompareAndSetVolatile",
            "weakCompareAndSetAcquire",
            "weakCompareAndSetRelease",
            "compareAndExchange",
            "compareAndExchangeAcquire",
            "compareAndExchangeRelease",
            "getAndSet",
            "getAndAdd",
            "getAndIncrement",
            "getAndDecrement",
            "incrementAndGet",
            "decrementAndGet",
            "addAndGet",
            "getAndUpdate",
            "updateAndGet",
            "getAndAccumulate",
            "accumulateAndGet",
            "flip",
            "and",
            "or",
            "xor",
            "andNot");

    /**
     * Calls known only to read an array passed at the given place (0 the first argument), by owner, name and place:
     * copies and comparisons.
     */
    private static final Set<String> READS_ARRAY = Set.of(
            "java/lang/System.arraycopy 0",
            "java/util/Arrays.copyOf 0",
            "java/util/Arrays.copyOfRange 0",
            "java/util/Arrays.equals 0",
            "java/util/Arrays.equals 1",
            "java/util/Arrays.equals 2",
            "java/util/Arrays.hashCode 0",
            "java/util/Arrays.binarySearch 0",
            "java/util/Arrays.toString 0",
            "java/util/Arrays.mismatch 0",
            "java/util/Arrays.mismatch 1",
            "java/util/Arrays.mismatch 2");

    /** Static methods that make an object no code can change: by owner and name. */
    private static final Set<String> IMMUTABLE_FACTORIES = Set.of(
            "java/util/List.of",
            "java/util/List.copyOf",
            "java/util/Set.of",
            "java/util/Set.copyOf",
            "java/util/Map.of",
            "java/util/Map.ofEntries",
            "java/util/Map.copyOf",
            "java/util/Collections.emptyList",
            "java/util/Collections.emptySet",
            "java/util/Collections.emptyMap",
            "java/util/Collections.singleton",
            "java/util/Collections.singletonList",
            "java/util/Collections.singletonMap",
            "java/util/Collections.unmodifiableList",
            "java/util/Collections.unmodifiableSet",
            "java/util/Collections.unmodifiableMap",
            "java/util/Collections.unmodifiableCollection");

    /** By class (internal name): its mutable static fields, each with where it changes. */
    private static final Map<String, Map<String, String>> BY_CLASS = new ConcurrentHashMap<>();

    /** By package (internal name, with a trailing slash): what its code does to static fields. */
    private static final Map<String, Scan> BY_PACKAGE = new ConcurrentHashMap<>();

    /**
     * What a package's code does to static fields (by {@code owner.name}): the first change after the field's class is
     * initialised ({@code "written in Clock.currentInstant"}), and the fields its initialiser sets to an object no code
     * can change (an empty array, {@code List.of}).
     */
    private record Scan(Map<String, String> changes, Set<String> constants) {}

    /**
     * The static fields of a JDK class (binary or internal name) that may change once it is initialised, each with
     * where ({@code "written in Clock.currentInstant"}), in the order the class declares them; empty if none, or if
     * the class has no class file.
     */
    public static Map<String, String> of(String className) {
        return BY_CLASS.computeIfAbsent(className.replace('.', '/'), MutableStatics::find);
    }

    private static Map<String, String> find(String internalName) {
        ClassNode cn = read(internalName);
        Map<String, String> out = new LinkedHashMap<>();
        if (cn == null) {
            return out;
        }
        Scan scan = BY_PACKAGE.computeIfAbsent(packageOf(internalName), MutableStatics::scan);
        for (FieldNode f : cn.fields) {
            String key = internalName + "." + f.name;
            if ((f.access & Opcodes.ACC_STATIC) == 0
                    || f.name.equals("$VALUES") && (cn.access & Opcodes.ACC_ENUM) != 0
                    || scan.constants.contains(key)) {
                continue;
            }
            String where = scan.changes.get(key);
            boolean open = (f.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0;
            if (where == null && open && (f.access & Opcodes.ACC_FINAL) == 0) {
                where = "public, not final";
            } else if (where == null && open && holdsMutable(f.desc)) {
                where = "public, its state open to any code";
            }
            if (where != null) {
                out.put(f.name, where);
            }
        }
        return out;
    }

    /** Whether a field of type {@code desc} holds an object whose state can change: an array, a collection... */
    private static boolean holdsMutable(String desc) {
        if (desc.startsWith("[")) {
            return true;
        }
        if (!desc.startsWith("L")) {
            return false;
        }
        String t = desc.substring(1, desc.length() - 1);
        return MUTABLE_TYPES.contains(t)
                || t.startsWith("java/util/concurrent/atomic/")
                || t.startsWith("java/util/") && t.indexOf('/', "java/util/".length()) < 0 && collectionName(t)
                || t.startsWith("java/util/concurrent/") && collectionName(t);
    }

    private static boolean collectionName(String t) {
        String simple = simple(t);
        return simple.endsWith("Map")
                || simple.endsWith("Set")
                || simple.endsWith("List")
                || simple.endsWith("Queue")
                || simple.endsWith("Deque")
                || simple.equals("Collection")
                || simple.equals("Vector")
                || simple.equals("Stack")
                || simple.equals("Hashtable");
    }

    private static Scan scan(String pkg) {
        Scan scan = new Scan(new HashMap<>(), new HashSet<>());
        for (String c : classesIn(pkg)) {
            ClassNode cn = read(c);
            if (cn != null) {
                for (MethodNode m : cn.methods) {
                    scan(cn, m, scan);
                }
            }
        }
        return scan;
    }

    private static void scan(ClassNode cn, MethodNode m, Scan scan) {
        String here = "%s in " + simple(cn.name) + "." + m.name;
        // A class's initialiser may do anything to its own statics.
        boolean init = m.name.equals("<clinit>");
        boolean analyse = false;
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof FieldInsnNode f && holdsMutable(f.desc)) {
                analyse = true;
            }
            if (insn instanceof FieldInsnNode f
                    && insn.getOpcode() == Opcodes.PUTSTATIC
                    && !(init && f.owner.equals(cn.name))) {
                scan.changes.putIfAbsent(f.owner + "." + f.name, here.formatted("written"));
            }
        }
        if (!analyse) {
            return;
        }
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new Origins()).analyze(cn.name, m);
        } catch (AnalyzerException e) {
            throw new IllegalStateException(cn.name + "." + m.name + m.desc, e);
        }
        Changed changed = (v, what) -> {
            for (AbstractInsnNode src : v.insns) {
                if (src instanceof FieldInsnNode f
                        && src.getOpcode() == Opcodes.GETSTATIC
                        && holdsMutable(f.desc)
                        && !(init && f.owner.equals(cn.name))) {
                    scan.changes.putIfAbsent(f.owner + "." + f.name, here.formatted(what));
                }
            }
        };
        for (int i = 0; i < m.instructions.size(); i++) {
            AbstractInsnNode insn = m.instructions.get(i);
            Frame<SourceValue> f = frames[i];
            if (f == null) {
                continue; // Unreachable.
            }
            int top = f.getStackSize() - 1;
            switch (insn.getOpcode()) {
                case Opcodes.IASTORE,
                        Opcodes.LASTORE,
                        Opcodes.FASTORE,
                        Opcodes.DASTORE,
                        Opcodes.BASTORE,
                        Opcodes.CASTORE,
                        Opcodes.SASTORE -> changed.at(f.getStack(top - 2), "elements written");
                case Opcodes.AASTORE -> {
                    changed.at(f.getStack(top - 2), "elements written");
                    changed.at(f.getStack(top), "stored in an array");
                }
                case Opcodes.ARETURN -> changed.at(f.getStack(top), "returned");
                case Opcodes.PUTFIELD -> changed.at(f.getStack(top), "stored");
                case Opcodes.PUTSTATIC -> {
                    FieldInsnNode put = (FieldInsnNode) insn;
                    if (!(init && put.owner.equals(cn.name))) {
                        changed.at(f.getStack(top), "stored");
                    } else if (constant(f.getStack(top), frames, m.instructions)) {
                        scan.constants.add(put.owner + "." + put.name);
                    }
                }
                case Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC, Opcodes.INVOKEINTERFACE -> {
                    MethodInsnNode call = (MethodInsnNode) insn;
                    int args = Type.getArgumentTypes(call.desc).length;
                    int first = top - args + 1;
                    if (insn.getOpcode() != Opcodes.INVOKESTATIC && CHANGES.contains(call.name)) {
                        changed.at(f.getStack(first - 1), "changed by " + call.name);
                    }
                    for (int a = 0; a < args; a++) {
                        if (!READS_ARRAY.contains(call.owner + "." + call.name + " " + a)) {
                            changed.at(f.getStack(first + a), "passed to " + simple(call.owner) + "." + call.name);
                        }
                    }
                }
                case Opcodes.INVOKEDYNAMIC -> {
                    int args = Type.getArgumentTypes(((InvokeDynamicInsnNode) insn).desc).length;
                    for (int a = 0; a < args; a++) {
                        changed.at(f.getStack(top - a), "captured by a lambda");
                    }
                }
                default -> {}
            }
        }
    }

    /** Records a change to each static field holding mutable state that a value may have come from. */
    @FunctionalInterface
    private interface Changed {
        void at(SourceValue v, String what);
    }

    /** Whether every object a value may be is one no code can change: an empty array, an immutable collection. */
    private static boolean constant(SourceValue v, Frame<SourceValue>[] frames, InsnList code) {
        for (AbstractInsnNode src : v.insns) {
            boolean empty = (src.getOpcode() == Opcodes.NEWARRAY || src.getOpcode() == Opcodes.ANEWARRAY)
                    && frames[code.indexOf(src)] instanceof Frame<SourceValue> f
                    && f.getStack(f.getStackSize() - 1).insns.stream().allMatch(n -> n.getOpcode() == Opcodes.ICONST_0);
            boolean immutable = src instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKESTATIC
                    && IMMUTABLE_FACTORIES.contains(call.owner + "." + call.name);
            if (!empty && !immutable) {
                return false;
            }
        }
        return !v.insns.isEmpty();
    }

    /** Where a value came from, through locals, copies and casts: the instructions that made it. */
    private static final class Origins extends SourceInterpreter {
        Origins() {
            super(Opcodes.ASM9);
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode insn, SourceValue value) {
            return value;
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode insn, SourceValue value) {
            return insn.getOpcode() == Opcodes.CHECKCAST ? value : super.unaryOperation(insn, value);
        }
    }

    private static String simple(String internalName) {
        return internalName.substring(internalName.lastIndexOf('/') + 1);
    }

    private static String packageOf(String internalName) {
        return internalName.substring(0, internalName.lastIndexOf('/') + 1);
    }

    private static ClassNode read(String internalName) {
        try (var in = ClassLoader.getPlatformClassLoader().getResourceAsStream(internalName + ".class")) {
            if (in == null) {
                return null;
            }
            ClassNode cn = new ClassNode();
            new ClassReader(in.readAllBytes()).accept(cn, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return cn;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static volatile FileSystem jrt;

    /** The classes of a JDK package (internal name, with a trailing slash), by internal name. */
    private static List<String> classesIn(String pkg) {
        if (jrt == null) {
            jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        }
        List<String> out = new ArrayList<>();
        try (Stream<Path> modules = Files.list(jrt.getPath("/modules"))) {
            for (Path module : modules.toList()) {
                Path dir = module.resolve(pkg);
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                try (Stream<Path> files = Files.list(dir)) {
                    files.map(p -> p.getFileName().toString())
                            .filter(n -> n.endsWith(".class") && !n.equals("module-info.class"))
                            .forEach(n -> out.add(pkg + n.substring(0, n.length() - ".class".length())));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }
}
