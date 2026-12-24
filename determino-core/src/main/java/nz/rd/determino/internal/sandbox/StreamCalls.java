package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Parallel streams and arrays: on the run's common pool, or refused where that is outside.
 */
final class StreamCalls {
    private final RewriteContext ctx;
    private final Surrogates copies;

    StreamCalls(RewriteContext ctx, Surrogates copies) {
        this.ctx = ctx;
        this.copies = copies;
    }

    private static final Set<String> STREAMS = Set.of(
            "java/util/stream/BaseStream",
            "java/util/stream/Stream",
            "java/util/stream/IntStream",
            "java/util/stream/LongStream",
            "java/util/stream/DoubleStream");

    /**
     * A stream that the JDK's code made (a collection's {@code stream()}, {@code IntStream.range}, a random's {@code
     * ints()}) is the JDK's own pipeline, whose parallel work would go to the host's common pool: after the call, it is
     * made the run's copy of the same stream ({@code CommonPoolRt.adoptStream}), which runs it on the run's. Not after
     * a stream's own intermediate operations (its result is a copy already), but after {@code parallel()}.
     */
    void adoptStream(MethodNode m, MethodInsnNode call) {
        if (!makesJdkStream(call)) {
            return;
        }
        Type returned = Type.getReturnType(call.desc);
        InsnList after = new InsnList();
        after.add(hook(
                CommonPoolRt.class, "adoptStream", "(Ljava/util/stream/BaseStream;)Ljava/util/stream/BaseStream;"));
        if (!returned.getInternalName().equals("java/util/stream/BaseStream")) {
            after.add(new TypeInsnNode(Opcodes.CHECKCAST, returned.getInternalName()));
        }
        m.instructions.insert(call, after);
    }

    /** Whether a call may return the JDK's own pipeline: a stream made by the JDK's code, or {@code parallel()} on one. */
    private boolean makesJdkStream(MethodInsnNode call) {
        return makesStream(call, false);
    }

    /** {@link #makesJdkStream}, or with {@code copies} a pipeline of the run's copies of the streams (java.util inside). */
    private boolean makesStream(MethodInsnNode call, boolean copies) {
        Type returned = Type.getReturnType(call.desc);
        return returned.getSort() == Type.OBJECT
                && STREAMS.contains(copies ? Program.realName(returned.getInternalName()) : returned.getInternalName())
                && !(SiteRewriter.isGuest(call.owner) && !call.owner.startsWith(Program.SURROGATE))
                && !(call.getOpcode() != Opcodes.INVOKESTATIC
                        && STREAMS.contains(copies ? Program.realName(call.owner) : call.owner)
                        && !call.name.equals("parallel"));
    }

    /**
     * Without the run's own common pool, a parallel stream of the JDK's would do its work on the host's: whether the
     * program's lambdas then run on a pool thread (the run lost) or all on the caller (finished) is up to the host's
     * timing. So a call that returns one ends the run, saying how to bring it inside ({@code
     * CommonPoolRt.parallelStreamOutside}). The same for the run's copies of the streams, whose work goes to the
     * host's pool too.
     */
    void refuseParallelStream(MethodNode m, MethodInsnNode call) {
        if (!makesStream(call, true)) {
            return;
        }
        InsnList after = new InsnList();
        after.add(new InsnNode(Opcodes.DUP));
        boolean jdk = makesJdkStream(call);
        after.add(
                new LdcInsnNode((jdk ? call.owner : Program.realName(call.owner)).replace('/', '.') + "." + call.name));
        after.add(
                jdk
                        ? hook(
                                CommonPoolRt.class,
                                "parallelStreamOutside",
                                "(Ljava/util/stream/BaseStream;Ljava/lang/String;)V")
                        : hook(CommonPoolRt.class, "parallelCopyOutside", "(Ljava/lang/Object;Ljava/lang/String;)V"));
        m.instructions.insert(call, after);
    }

    /**
     * The same for {@code Arrays}' parallel methods that are given the program's code, on arrays long enough for the JDK to
     * hand part of the work to the pool ({@code CommonPoolRt.parallelArraysOutside}). Shorter ones run on the caller.
     */
    void refuseParallelArrays(MethodNode m, MethodInsnNode call) {
        if (!ctx.asProgram()
                || call.getOpcode() != Opcodes.INVOKESTATIC
                || !Program.realName(call.owner).equals("java/util/Arrays")
                || !Hooks.has(CommonPoolRt.class, "arrays_" + call.name, call.desc.replace(Program.SURROGATE, ""))) {
            return;
        }
        Type[] args = Type.getArgumentTypes(call.desc);
        boolean range = args.length > 2; // (array, from, to), and a comparator or an operator.
        InsnList before = new InsnList();
        Operands held = Operands.take(m, args, 0, before);
        before.add(held.load(0));
        before.add(range ? held.load(1) : new InsnNode(Opcodes.ICONST_0));
        before.add(range ? held.load(2) : new InsnNode(Opcodes.ICONST_M1));
        before.add(new LdcInsnNode(call.name));
        before.add(hook(CommonPoolRt.class, "parallelArraysOutside", "(Ljava/lang/Object;IILjava/lang/String;)V"));
        held.back(before);
        m.instructions.insertBefore(call, before);
    }

    /** The same for a {@code ConcurrentHashMap}'s bulk operations, which take a threshold first. */
    void refuseParallelMap(MethodNode m, MethodInsnNode call) {
        String map = "java/util/concurrent/ConcurrentHashMap";
        if (!ctx.asProgram()
                || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                || !call.desc.startsWith("(J")
                || !call.name.startsWith("forEach") && !call.name.startsWith("search") && !call.name.startsWith("reduce")
                || !Program.realName(call.owner).equals(map)
                        && !ctx.facts.isA(call.owner, map)
                        && !ctx.facts.isA(call.owner, Program.SURROGATE + map)) {
            return;
        }
        InsnList before = new InsnList();
        Operands held = Operands.take(m, Type.getArgumentTypes(call.desc), 0, before);
        before.add(new InsnNode(Opcodes.DUP));
        before.add(held.load(0));
        before.add(new LdcInsnNode(call.name));
        before.add(hook(CommonPoolRt.class, "parallelMapOutside", "(Ljava/lang/Object;JLjava/lang/String;)V"));
        held.back(before);
        m.instructions.insertBefore(call, before);
    }
}
