package nz.rd.determino.internal.sandbox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import nz.rd.determino.internal.host.HostUnsafe;
import nz.rd.determino.internal.sandbox.Sites.Site;
import nz.rd.determino.internal.scope.Scope;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * What the JVM says of a null that an instruction met (JEP 358): {@code Cannot read field "x" because "a.b" is null}. A
 * hook in the instruction's place throws the NullPointerException itself, and the JVM explains only its own. So the
 * text is made here, from the method as the program has it, when the exception is thrown: a run without one pays
 * nothing.
 */
final class NullText {
    /** How deep the JVM follows where a null is from. */
    private static final int DEPTH = 5;

    private final Program program;

    NullText(Program program) {
        this.program = program;
    }

    /** The exception for a null met by the instruction at {@code site}, an access to a field or an array's element. */
    NullPointerException at(Site site) {
        String where = site.where();
        int colon = where.lastIndexOf(':');
        if (site.code() == null || colon < 0) {
            return new NullPointerException();
        }
        boolean element = site.name().equals("[]");
        String method = where.substring(where.indexOf('.') + 1, colon);
        String text;
        try {
            text = text(
                    site.code(),
                    method,
                    Integer.parseInt(where.substring(colon + 1)),
                    element
                            ? NullText::isElement
                            : i -> i instanceof FieldInsnNode f
                                    && (f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.PUTFIELD)
                                    && f.name.equals(site.name()),
                    program.sites.placeAmongLike(site));
        } catch (RuntimeException | java.io.IOException e) {
            text = null; // A class file that can't be read or followed: no text, rather than another exception.
        }
        return new NullPointerException(text);
    }

    /** The exception for a {@code synchronized} block's null, met in the program's code that called the hook. */
    NullPointerException monitor() {
        return here(i -> i.getOpcode() == Opcodes.MONITORENTER);
    }

    /** The exception for a call's null receiver, the call replaced by a hook; {@code desc} null: whatever it is. */
    NullPointerException call(String name, String desc) {
        return here(i -> i instanceof MethodInsnNode call
                && call.getOpcode() != Opcodes.INVOKESTATIC
                && call.name.equals(name)
                && (desc == null || call.desc.equals(desc)));
    }

    /**
     * An exception that a handler of the program's caught, or that ended a thread: if it is the JVM's own for a null, or
     * was caused by one, it says what it would of the program's own code. The JVM made its text from the rewritten code,
     * where a null read from a field is what a hook returned.
     */
    void explain(Throwable thrown) {
        if (ClassInit.MESSAGE == 0 || ClassInit.CAUSE == 0) {
            return; // This JVM doesn't let them be read.
        }
        Throwable t = thrown;
        for (int i = 0; t != null && i < 8; i++) {
            FastThrow.check(t);
            if (t.getClass() == NullPointerException.class) {
                String said = t.getMessage();
                if (said != null
                        && said.startsWith("Cannot ")
                        && (said.contains("\"nz.rd.determino.internal.")
                                || said.contains("because \"<")
                                || said.contains(Scope.SURROGATE))
                        && explained(said, t.getStackTrace()) instanceof String text) {
                    HostUnsafe.putReference(t, ClassInit.MESSAGE, text);
                }
            }
            // The field, not getCause: a class of the program's may override that, and it isn't the program that asks.
            Object cause = HostUnsafe.getReference(t, ClassInit.CAUSE);
            t = cause == t ? null : (Throwable) cause;
        }
    }

    /** {@code said}, a text the JVM made from the rewritten code, as from the program's; or null. */
    private String explained(String said, StackTraceElement[] stack) {
        int because = said.indexOf(" because ");
        String action = (because < 0 ? said : said.substring(0, because)).replace(Scope.SURROGATE, "");
        for (StackTraceElement at : stack) {
            if (isHelper(at.getMethodName())
                    || at.getClassName().startsWith("nz.rd.determino.internal.")
                            && !at.getClassName().startsWith("nz.rd.determino.internal.guest.")) {
                continue;
            }
            return program.nullTexts.computeIfAbsent(at + " " + said, k -> {
                try {
                    String text = text(
                            at.getClassName(),
                            at.getMethodName(),
                            at.getLineNumber(),
                            i -> i.getOpcode() == Opcodes.ARRAYLENGTH && action.endsWith("the array length")
                                    || i.getOpcode() == Opcodes.ATHROW && action.endsWith("throw exception")
                                    || i instanceof MethodInsnNode call
                                            && call.getOpcode() != Opcodes.INVOKESTATIC
                                            && action.endsWith(" \"" + method(call) + "\""),
                            null);
                    return text == null ? action : text; // Which of several it was can't be told: at least what failed.
                } catch (RuntimeException | java.io.IOException e) {
                    return said;
                }
            });
        }
        return null;
    }

    /** Whether the rewriter added the method, to make a call of the program's in. */
    private static boolean isHelper(String method) {
        return method.startsWith("$determino$");
    }

    private NullPointerException here(Predicate<AbstractInsnNode> is) {
        StackWalker.StackFrame at = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .walk(frames -> frames.filter(f -> Program.loaderOf(f.getDeclaringClass()) instanceof Program.Loader
                                && !isHelper(f.getMethodName()))
                        .findFirst()
                        .orElse(null));
        String text = null;
        if (at != null) {
            try {
                text = text(at.getClassName(), at.getMethodName(), at.getLineNumber(), is, null);
            } catch (RuntimeException | java.io.IOException e) {
                text = null;
            }
        }
        return new NullPointerException(text);
    }

    private static boolean isElement(AbstractInsnNode i) {
        int op = i.getOpcode();
        return op >= Opcodes.IALOAD && op <= Opcodes.SALOAD || op >= Opcodes.IASTORE && op <= Opcodes.SASTORE;
    }

    /**
     * The text for the instruction on {@code line} of a method of that name that {@code is} picks: the {@code place[0]}-th
     * of {@code place[1]} such, or the only one, or any if they'd all say the same. Null if it can't be told which.
     */
    private String text(String code, String method, int line, Predicate<AbstractInsnNode> is, int[] place)
            throws java.io.IOException {
        String internal = code.replace('.', '/');
        byte[] file = program.classFile(internal);
        if (file == null) {
            return null;
        }
        ClassNode cn = new ClassNode();
        new ClassReader(file).accept(cn, ClassReader.SKIP_FRAMES);
        List<String> texts = new ArrayList<>();
        for (MethodNode m : cn.methods) {
            if (!m.name.equals(method) && !(m.name.equals("<clinit>") && method.contains("clinit"))) {
                continue;
            }
            Told told = null;
            int at = 0;
            for (AbstractInsnNode i : m.instructions) {
                if (i instanceof LineNumberNode l) {
                    at = l.line;
                } else if (at == line && is.test(i)) {
                    told = told == null ? new Told(cn, m) : told;
                    texts.add(told.of(i));
                }
            }
        }
        if (place != null && place[1] == texts.size()) {
            return texts.get(place[0]);
        }
        return Set.copyOf(texts).size() == 1 ? texts.get(0) : null;
    }

    /** Where each value on the stack is from: through copies on the stack and casts, as the JVM follows them. */
    private static final class Sources extends SourceInterpreter {
        Sources() {
            super(Opcodes.ASM9);
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode insn, SourceValue value) {
            return insn instanceof VarInsnNode ? super.copyOperation(insn, value) : value;
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode insn, SourceValue value) {
            return insn.getOpcode() == Opcodes.CHECKCAST ? value : super.unaryOperation(insn, value);
        }
    }

    /** The texts of one method's instructions. */
    private static final class Told {
        private final MethodNode m;
        private final AbstractInsnNode[] insns;
        private final Map<AbstractInsnNode, Integer> index = new HashMap<>();
        private final Frame<SourceValue>[] frames;

        Told(ClassNode cn, MethodNode m) {
            this.m = m;
            insns = m.instructions.toArray();
            for (int i = 0; i < insns.length; i++) {
                index.put(insns[i], i);
            }
            try {
                frames = new Analyzer<>(new Sources()).analyze(cn.name, m);
            } catch (AnalyzerException e) {
                throw new IllegalStateException(e);
            }
        }

        String of(AbstractInsnNode insn) {
            int op = insn.getOpcode();
            int down; // How far below the top of the stack the null is.
            String action;
            if (insn instanceof FieldInsnNode f) {
                boolean reads = op == Opcodes.GETFIELD;
                down = reads ? 0 : 1;
                action = "Cannot " + (reads ? "read" : "assign") + " field \"" + f.name + "\"";
            } else if (insn instanceof MethodInsnNode call) {
                down = Type.getArgumentTypes(call.desc).length;
                action = "Cannot invoke \"" + method(call) + "\"";
            } else if (op == Opcodes.ARRAYLENGTH) {
                down = 0;
                action = "Cannot read the array length";
            } else if (op == Opcodes.ATHROW) {
                down = 0;
                action = "Cannot throw exception";
            } else if (op == Opcodes.MONITORENTER) {
                down = 0;
                action = "Cannot enter synchronized block";
            } else {
                boolean loads = op <= Opcodes.SALOAD;
                down = loads ? 1 : 2;
                String[] types = {"int", "long", "float", "double", "object", "byte/boolean", "char", "short"};
                action = "Cannot " + (loads ? "load from " : "store to ")
                        + types[op - (loads ? Opcodes.IALOAD : Opcodes.IASTORE)] + " array";
            }
            AbstractInsnNode from = source(insn, down);
            if (from instanceof MethodInsnNode call) {
                return action + " because the return value of \"" + method(call) + "\" is null";
            }
            String what = from == null ? null : described(from, DEPTH);
            return what == null ? action : action + " because \"" + what + "\" is null";
        }

        /** The one instruction that put the value {@code down} below the top of the stack that {@code insn} finds; or null. */
        private AbstractInsnNode source(AbstractInsnNode insn, int down) {
            Frame<SourceValue> f = frames[index.get(insn)];
            if (f == null || f.getStackSize() <= down) {
                return null;
            }
            Set<AbstractInsnNode> from = f.getStack(f.getStackSize() - 1 - down).insns;
            return from.size() == 1 ? from.iterator().next() : null;
        }

        private String described(AbstractInsnNode i, int depth) {
            if (depth == 0) {
                return null;
            }
            int op = i.getOpcode();
            if (op == Opcodes.ACONST_NULL) {
                return "null";
            }
            if (op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5) {
                return String.valueOf(op - Opcodes.ICONST_0);
            }
            if (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH) {
                return String.valueOf(((IntInsnNode) i).operand);
            }
            if (i instanceof VarInsnNode v) {
                return local(v);
            }
            if (i instanceof MethodInsnNode call) {
                return method(call);
            }
            if (i instanceof FieldInsnNode f) {
                if (op == Opcodes.GETSTATIC) {
                    return external(Type.getObjectType(f.owner)) + "." + f.name;
                }
                AbstractInsnNode from = source(i, 0);
                String on = from == null ? null : described(from, depth - 1);
                return on == null ? f.name : on + "." + f.name;
            }
            if (i instanceof InsnNode && op >= Opcodes.IALOAD && op <= Opcodes.SALOAD) {
                AbstractInsnNode from = source(i, 1), at = source(i, 0);
                String array = from == null ? null : described(from, depth - 1);
                String element = at == null ? null : described(at, depth - 1);
                return (array == null ? "<array>" : array) + "[" + (element == null ? "..." : element) + "]";
            }
            return null;
        }

        /** A local's name, as the class file has it if it was compiled with them. */
        private String local(VarInsnNode v) {
            int at = index.get(v);
            for (LocalVariableNode l : m.localVariables == null ? List.<LocalVariableNode>of() : m.localVariables) {
                if (l.index == v.var && index.get(l.start) <= at && at < index.get(l.end)) {
                    return l.name;
                }
            }
            boolean instance = (m.access & Opcodes.ACC_STATIC) == 0;
            if (instance && v.var == 0) {
                return "this";
            }
            int slot = instance ? 1 : 0;
            Type[] parameters = Type.getArgumentTypes(m.desc);
            for (int p = 0; p < parameters.length; p++) {
                if (slot == v.var) {
                    return "<parameter" + (p + 1) + ">";
                }
                slot += parameters[p].getSize();
            }
            return "<local" + v.var + ">";
        }
    }

    private static String method(MethodInsnNode call) {
        List<String> parameters = new ArrayList<>();
        for (Type t : Type.getArgumentTypes(call.desc)) {
            parameters.add(external(t));
        }
        return external(Type.getObjectType(call.owner)) + "." + call.name + "(" + String.join(", ", parameters) + ")";
    }

    /** A type's name as the JVM says it here: {@code Object} and {@code String} without their package. */
    private static String external(Type t) {
        return t.getClassName().replaceFirst("^java\\.lang\\.(Object|String)(?=$|\\[)", "$1");
    }
}
