package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/** One call that a thread is in. */
public final class Call {
    /** So many words describe a call in the library's answer. {@link #Call} names each. */
    private static final int WORDS = 10;

    private final EmulatedProcess process;
    private final String className;
    private final String method;
    private final String descriptor;
    private final OptionalInt line;
    private final OptionalInt bytecode;
    private final String instruction;
    private final long[] locals;
    private final long[] operands;
    private final Map<String, Integer> slots;
    private final OptionalInt loader;

    private Call(EmulatedProcess process, List<String> words) {
        this.process = process;
        className = words.get(0);
        method = words.get(1);
        descriptor = words.get(2);
        line = number(words.get(3));
        bytecode = number(words.get(4));
        instruction = words.get(5);
        locals = numbers(words.get(6));
        operands = numbers(words.get(7));
        slots = slots(words.get(8));
        loader = number(words.get(9));
    }

    static List<Call> all(EmulatedProcess process, List<String> words) {
        List<Call> all = new ArrayList<>();
        for (int i = 0; i < words.size(); i += WORDS) {
            all.add(new Call(process, words.subList(i, i + WORDS)));
        }
        return all;
    }

    /** Empty for what the JVM does without a class file. */
    public String className() {
        return className;
    }

    /** The number of the class's loader, if it is one of the program's own. */
    public OptionalInt loader() {
        return loader;
    }

    public String method() {
        return method;
    }

    public String descriptor() {
        return descriptor;
    }

    public OptionalInt line() {
        return line;
    }

    /** The position in the bytes of the method's code. */
    public OptionalInt bytecode() {
        return bytecode;
    }

    /** The next instruction, as the process has it; for a method that called another, the call. */
    public String instruction() {
        return instruction;
    }

    public long[] locals() {
        return locals.clone();
    }

    public long[] operands() {
        return operands.clone();
    }

    /**
     * The local variables by name, if the class was compiled with {@code -g}. In a method without names, such as the JDK's own,
     * {@code this} and the parameters {@code arg0}, {@code arg1} and so on, with what is in their slots now.
     */
    public Map<String, Long> rawLocals() {
        Map<String, Long> all = new LinkedHashMap<>();
        slots.forEach((name, slot) -> all.put(name, locals[slot]));
        return all;
    }

    /** What this local refers to: see {@link EmulatedProcess#objectAt}. In an instance method, local 0 is {@code this}. */
    public Object local(int n) {
        return process.objectAt(locals[n]);
    }

    public Object local(String name) {
        Integer slot = slots.get(name);
        if (slot == null) {
            throw new IllegalArgumentException("no local variable " + name + " in " + this);
        }
        return local(slot);
    }

    private static OptionalInt number(String text) {
        return text.isEmpty() ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(text));
    }

    private static long[] numbers(String text) {
        return text.isEmpty() ? new long[0] : Arrays.stream(text.split(" ")).mapToLong(Long::parseLong).toArray();
    }

    /** A line for each local: its slot and its name. */
    private static Map<String, Integer> slots(String text) {
        Map<String, Integer> slots = new LinkedHashMap<>();
        for (String line : text.isEmpty() ? new String[0] : text.split("\n")) {
            int space = line.indexOf(' ');
            slots.put(line.substring(space + 1), Integer.valueOf(line.substring(0, space)));
        }
        return Collections.unmodifiableMap(slots);
    }

    @Override
    public String toString() {
        String name = className.isEmpty() ? method : className + "." + method;
        return line.isPresent() ? name + ":" + line.getAsInt() : name;
    }
}
