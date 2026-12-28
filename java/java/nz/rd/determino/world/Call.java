package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/** One call that a thread is in. */
public final class Call {
    private static final int WORDS = 10;
    private final EmulatedProcess process;
    private final List<String> words;

    private Call(EmulatedProcess process, List<String> words) {
        this.process = process;
        this.words = words;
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
        return words.get(0);
    }

    /** The number of the class's loader, if it is one of the program's own. */
    public OptionalInt loader() {
        return number(words.get(9));
    }

    public String method() {
        return words.get(1);
    }

    public String descriptor() {
        return words.get(2);
    }

    public OptionalInt line() {
        return number(words.get(3));
    }

    /** The position in the bytes of the method's code. */
    public OptionalInt bytecode() {
        return number(words.get(4));
    }

    /** The next instruction, as the process has it; for a method that called another, the call. */
    public String instruction() {
        return words.get(5);
    }

    public long[] locals() {
        return numbers(words.get(6));
    }

    public long[] operands() {
        return numbers(words.get(7));
    }

    /** The locals here that the class file has names for, if it was compiled with {@code -g}. */
    public Map<String, Long> rawLocals() {
        Map<String, Long> all = new LinkedHashMap<>();
        long[] locals = locals();
        for (String line : words.get(8).split("\n")) {
            if (!line.isEmpty()) {
                int space = line.indexOf(' ');
                all.put(line.substring(space + 1), locals[Integer.parseInt(line.substring(0, space))]);
            }
        }
        return all;
    }

    /** What this local refers to: see {@link EmulatedProcess#objectAt}. In an instance method, local 0 is {@code this}. */
    public Object local(int n) {
        return process.objectAt(locals()[n]);
    }

    public Object local(String name) {
        Long value = rawLocals().get(name);
        if (value == null) {
            throw new IllegalArgumentException("no local variable " + name + " in " + this);
        }
        return process.objectAt(value);
    }

    private static OptionalInt number(String text) {
        return text.isEmpty() ? OptionalInt.empty() : OptionalInt.of(Integer.parseInt(text));
    }

    private static long[] numbers(String text) {
        return text.isEmpty() ? new long[0] : java.util.Arrays.stream(text.split(" ")).mapToLong(Long::parseLong).toArray();
    }

    @Override
    public String toString() {
        String name = className().isEmpty() ? method() : className() + "." + method();
        return line().isPresent() ? name + ":" + line().getAsInt() : name;
    }
}
