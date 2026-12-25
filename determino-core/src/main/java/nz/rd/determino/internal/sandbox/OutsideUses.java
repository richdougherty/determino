package nz.rd.determino.internal.sandbox;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import nz.rd.determino.internal.jdk.JdkClasses;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * Which calls of a method are on an object that another thread may have, of the classes that aren't thread-safe and are left
 * outside ({@link #CLASSES}). Most builders are made, used and read in one method and go nowhere else: a call on one of
 * those needs no look at who used it last ({@link ConcurrentUse#outside}), and there are a great many.
 */
final class OutsideUses {
    /** What sets how a format reads and writes: a change under a thread that formats. */
    private static final Set<String> SETTINGS = Set.of(
            "applyLocalizedPattern",
            "applyPattern",
            "set2DigitYearStart",
            "setCalendar",
            "setChoices",
            "setCurrency",
            "setDateFormatSymbols",
            "setDecimalFormatSymbols",
            "setDecimalSeparatorAlwaysShown",
            "setFormat",
            "setFormatByArgumentIndex",
            "setFormats",
            "setFormatsByArgumentIndex",
            "setGroupingSize",
            "setGroupingUsed",
            "setLenient",
            "setLocale",
            "setMaximumFractionDigits",
            "setMaximumIntegerDigits",
            "setMinimumFractionDigits",
            "setMinimumIntegerDigits",
            "setMultiplier",
            "setNegativePrefix",
            "setNegativeSuffix",
            "setNumberFormat",
            "setParseBigDecimal",
            "setParseIntegerOnly",
            "setPositivePrefix",
            "setPositiveSuffix",
            "setRoundingMode",
            "setStrict",
            "setTimeZone");

    /** Those of a format that works in fields of its own, so that also formatting and parsing change it. */
    private static final Set<String> FORMATS = Stream.concat(
                    SETTINGS.stream(), Stream.of("format", "formatToCharacterIterator", "parse", "parseObject"))
            .collect(Collectors.toUnmodifiableSet());

    private static final Set<String> CODES = Set.of(
            "canEncode",
            "decode",
            "encode",
            "flush",
            "onMalformedInput",
            "onUnmappableCharacter",
            "replaceWith",
            "reset");

    /**
     * Classes that their documentation says aren't thread-safe, or that keep what they have got to in plain fields, by their
     * internal names, and which of their methods change one: every other only reads it. A class of the JDK's that extends one
     * is as it is ({@code java.sql.Timestamp}). Not {@code ByteBuffer}: threads use one at places of their own.
     */
    private static final Map<String, Set<String>> CHANGE = Map.ofEntries(
            Map.entry(
                    "java/util/Date",
                    Set.of(
                            "setTime",
                            "setYear",
                            "setMonth",
                            "setDate",
                            "setHours",
                            "setMinutes",
                            "setSeconds",
                            "setNanos")),
            Map.entry(
                    "java/util/Calendar",
                    Set.of(
                            "add",
                            "clear",
                            "roll",
                            "set",
                            "setFirstDayOfWeek",
                            "setGregorianChange",
                            "setLenient",
                            "setMinimalDaysInFirstWeek",
                            "setTime",
                            "setTimeInMillis",
                            "setTimeZone",
                            "setWeekDate")),
            Map.entry(
                    "java/util/TimeZone",
                    Set.of("setDSTSavings", "setEndRule", "setID", "setRawOffset", "setStartRule", "setStartYear")),
            Map.entry(
                    "java/util/Scanner",
                    Set.of(
                            "close",
                            "findAll",
                            "findInLine",
                            "findWithinHorizon",
                            "hasNext",
                            "hasNextBigDecimal",
                            "hasNextBigInteger",
                            "hasNextBoolean",
                            "hasNextByte",
                            "hasNextDouble",
                            "hasNextFloat",
                            "hasNextInt",
                            "hasNextLine",
                            "hasNextLong",
                            "hasNextShort",
                            "next",
                            "nextBigDecimal",
                            "nextBigInteger",
                            "nextBoolean",
                            "nextByte",
                            "nextDouble",
                            "nextFloat",
                            "nextInt",
                            "nextLine",
                            "nextLong",
                            "nextShort",
                            "reset",
                            "skip",
                            "tokens",
                            "useDelimiter",
                            "useLocale",
                            "useRadix")),
            Map.entry("java/util/Formatter", Set.of("close", "flush", "format")),
            Map.entry("java/util/IntSummaryStatistics", Set.of("accept", "combine")),
            Map.entry("java/util/LongSummaryStatistics", Set.of("accept", "combine")),
            Map.entry("java/util/DoubleSummaryStatistics", Set.of("accept", "combine")),
            Map.entry(
                    "java/util/SplittableRandom",
                    Set.of(
                            "doubles",
                            "ints",
                            "longs",
                            "nextBoolean",
                            "nextBytes",
                            "nextDouble",
                            "nextExponential",
                            "nextFloat",
                            "nextGaussian",
                            "nextInt",
                            "nextLong",
                            "split",
                            "splits")),
            Map.entry("java/text/Format", Set.of()), // Calls name it; what changes one goes by the class nearest it.
            Map.entry("java/text/DateFormat", FORMATS),
            Map.entry("java/text/SimpleDateFormat", FORMATS),
            Map.entry("java/text/NumberFormat", SETTINGS),
            Map.entry("java/text/DecimalFormat", FORMATS),
            Map.entry("java/text/CompactNumberFormat", FORMATS),
            Map.entry("java/text/ChoiceFormat", SETTINGS),
            Map.entry("java/text/MessageFormat", FORMATS),
            Map.entry(
                    "java/text/BreakIterator",
                    Set.of("first", "following", "isBoundary", "last", "next", "preceding", "previous", "setText")),
            Map.entry("java/nio/charset/CharsetDecoder", CODES),
            Map.entry("java/nio/charset/CharsetEncoder", CODES),
            Map.entry("java/security/MessageDigest", Set.of("digest", "reset", "update")),
            Map.entry(
                    "java/security/Signature",
                    Set.of("initSign", "initVerify", "setParameter", "sign", "update", "verify")),
            Map.entry("javax/crypto/Mac", Set.of("doFinal", "init", "reset", "update")),
            Map.entry("javax/crypto/Cipher", Set.of("doFinal", "init", "unwrap", "update", "updateAAD", "wrap")),
            Map.entry("java/util/zip/CRC32", Set.of("reset", "update")),
            Map.entry("java/util/zip/CRC32C", Set.of("reset", "update")),
            Map.entry("java/util/zip/Adler32", Set.of("reset", "update")));

    /** The classes, by their internal names: those, and two that {@link ConcurrentUse} knows. */
    static final Set<String> CLASSES = Stream.concat(
                    CHANGE.keySet().stream(), Stream.of("java/lang/StringBuilder", "java/util/regex/Matcher"))
            .collect(Collectors.toUnmodifiableSet());

    /** Those whose methods that return one return the object itself. */
    private static final Set<String> RETURN_THEMSELVES =
            Set.of("java/lang/StringBuilder", "java/util/regex/Matcher", "java/util/Formatter", "java/util/Scanner");

    /** The one of {@link #CHANGE} that an object's class is or extends, by its internal name; null if none, or if its class isn't the JDK's. */
    static String of(Object o) {
        return KIND.get(o.getClass());
    }

    private static final ClassValue<String> KIND = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> c) {
            if (JdkClasses.isJdk(c)) {
                for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                    String name = k.getName().replace('.', '/');
                    if (CHANGE.containsKey(name)) {
                        return name;
                    }
                }
            }
            return null;
        }
    };

    /** Whether {@code method} changes an object of {@code kind} ({@link #of}). */
    static boolean changes(String kind, String method) {
        return CHANGE.get(kind).contains(method);
    }

    /** Whether a call on one returns the object it is on. */
    static boolean returnsItself(MethodInsnNode call) {
        return RETURN_THEMSELVES.contains(call.owner)
                && Type.getReturnType(call.desc).getInternalName().equals(call.owner);
    }

    /** The JDK's methods that read a builder they are given, or write to it, and don't keep it. */
    private static final Set<String> DONT_KEEP = Set.of(
            "append",
            "appendReplacement",
            "appendTail",
            "contentEquals",
            "equals",
            "insert",
            "print",
            "println",
            "valueOf");

    private static final Set<String> TEXTS =
            Set.of("java/lang/String", "java/lang/StringBuilder", "java/lang/StringBuffer");

    /** Where a value came from that isn't an instruction: a parameter, or a local not set yet. */
    private static final AbstractInsnNode ELSEWHERE = new InsnNode(Opcodes.NOP);

    private OutsideUses() {}

    /** The method's calls, constructors and concatenations that use such an object, as it is written, if threads may share it. */
    static Set<AbstractInsnNode> shared(String owner, MethodNode m) {
        boolean any = false;
        for (AbstractInsnNode insn : m.instructions) {
            any |= uses(insn);
        }
        if (!any) {
            return Set.of();
        }
        Set<AbstractInsnNode> shared = Collections.newSetFromMap(new IdentityHashMap<>());
        AbstractInsnNode[] insns = m.instructions.toArray();
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new Origins()).analyze(owner, m);
        } catch (AnalyzerException | RuntimeException e) {
            for (AbstractInsnNode insn : insns) {
                if (uses(insn)) {
                    shared.add(insn); // Not known to be the method's own.
                }
            }
            return shared;
        }
        Set<AbstractInsnNode> left = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < insns.length; i++) {
            if (frames[i] != null) {
                leaves(insns[i], frames[i], left);
            }
        }
        for (int i = 0; i < insns.length; i++) {
            Frame<SourceValue> f = frames[i];
            if (f == null || !uses(insns[i])) {
                continue;
            }
            Type[] args = Type.getArgumentTypes(desc(insns[i]));
            int at = f.getStackSize() - args.length;
            boolean out = insns[i] instanceof MethodInsnNode call
                    && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                    && CLASSES.contains(call.owner)
                    && !own(f.getStack(at - 1), left);
            for (int a = 0; a < args.length; a++) {
                out |= oneOf(args[a]) && !own(f.getStack(at + a), left);
            }
            if (out) {
                shared.add(insns[i]);
            }
        }
        return shared;
    }

    static boolean oneOf(Type t) {
        return t.getSort() == Type.OBJECT && CLASSES.contains(t.getInternalName());
    }

    private static String desc(AbstractInsnNode insn) {
        return insn instanceof MethodInsnNode call ? call.desc : ((InvokeDynamicInsnNode) insn).desc;
    }

    /** Whether it is a call on such an object, or one given one that reads it or writes to it unseen. */
    private static boolean uses(AbstractInsnNode insn) {
        if (insn instanceof MethodInsnNode call
                && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                && CLASSES.contains(call.owner)) {
            return true;
        }
        if (insn instanceof MethodInsnNode || insn instanceof InvokeDynamicInsnNode) {
            if (!keeps(insn)) {
                for (Type t : Type.getArgumentTypes(desc(insn))) {
                    if (oneOf(t)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Whether a call may keep what it is given, or show it to other threads. */
    private static boolean keeps(AbstractInsnNode insn) {
        if (insn instanceof InvokeDynamicInsnNode indy) {
            return !indy.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory");
        }
        MethodInsnNode call = (MethodInsnNode) insn;
        return !(call.name.equals("<init>")
                ? TEXTS.contains(call.owner)
                : call.owner.startsWith("java/") && DONT_KEEP.contains(call.name));
    }

    /** Whether every object {@code v} may be was made in this method and hasn't left it. */
    private static boolean own(SourceValue v, Set<AbstractInsnNode> left) {
        for (AbstractInsnNode from : v.insns) {
            if (!made(from) || left.contains(from)) {
                return false;
            }
        }
        return true;
    }

    private static boolean made(AbstractInsnNode insn) {
        return insn.getOpcode() == Opcodes.ACONST_NULL
                || insn.getOpcode() == Opcodes.NEW && CLASSES.contains(((TypeInsnNode) insn).desc)
                || insn instanceof MethodInsnNode call
                        && call.owner.equals("java/util/regex/Pattern")
                        && call.name.equals("matcher");
    }

    /** Adds what {@code insn} lets out of the method: stored in a field or an array, returned, or given to code that may keep it. */
    private static void leaves(AbstractInsnNode insn, Frame<SourceValue> f, Set<AbstractInsnNode> left) {
        int top = f.getStackSize() - 1;
        switch (insn.getOpcode()) {
            case Opcodes.PUTFIELD, Opcodes.PUTSTATIC, Opcodes.AASTORE, Opcodes.ARETURN -> left.addAll(
                    f.getStack(top).insns);
            case Opcodes.INVOKEVIRTUAL,
                    Opcodes.INVOKESPECIAL,
                    Opcodes.INVOKESTATIC,
                    Opcodes.INVOKEINTERFACE,
                    Opcodes.INVOKEDYNAMIC -> {
                if (keeps(insn)) {
                    for (int a = Type.getArgumentTypes(desc(insn)).length; a > 0; a--) {
                        left.addAll(f.getStack(top - a + 1).insns);
                    }
                }
            }
            default -> {}
        }
    }

    /**
     * Each reference as the instructions that made it, or as {@link #UNKNOWN} if it isn't such an object made here: a copy is
     * what it is a copy of. In a big method nearly all are unknown, and joining that costs nothing.
     */
    private static final class Origins extends ReferenceSources {
        private static final SourceValue UNKNOWN = new SourceValue(1, Set.of(ELSEWHERE));

        @Override
        public SourceValue newValue(Type type) {
            return type == null || type.getSort() >= Type.ARRAY && type.getSort() != Type.METHOD
                    ? UNKNOWN
                    : super.newValue(type);
        }

        @Override
        public SourceValue newParameterValue(boolean isInstanceMethod, int local, Type type) {
            return newValue(type);
        }

        @Override
        public SourceValue newExceptionValue(TryCatchBlockNode block, Frame<SourceValue> handler, Type type) {
            return newValue(type);
        }

        private static SourceValue known(AbstractInsnNode insn, SourceValue v) {
            return untracked(v) || made(insn) ? v : UNKNOWN;
        }

        @Override
        public SourceValue newOperation(AbstractInsnNode insn) {
            return known(insn, super.newOperation(insn));
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode insn, SourceValue value) {
            return value;
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode insn, SourceValue value) {
            return insn.getOpcode() == Opcodes.CHECKCAST ? value : known(insn, super.unaryOperation(insn, value));
        }

        @Override
        public SourceValue binaryOperation(AbstractInsnNode insn, SourceValue value1, SourceValue value2) {
            return known(insn, super.binaryOperation(insn, value1, value2));
        }

        @Override
        public SourceValue naryOperation(AbstractInsnNode insn, List<? extends SourceValue> values) {
            // A builder's methods that return one return itself; an Appendable's do too.
            return insn instanceof MethodInsnNode call && itself(call)
                    ? values.get(0)
                    : known(insn, super.naryOperation(insn, values));
        }

        private static boolean itself(MethodInsnNode call) {
            return call.getOpcode() != Opcodes.INVOKESTATIC
                    && (OutsideUses.returnsItself(call) || call.desc.endsWith(")Ljava/lang/Appendable;"));
        }
    }
}
