package tools;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The programs' class files and the answers of a real JVM, kept so that any machine that runs bytecode can be tried
 * against them. A program is a public static method that takes nothing and gives a String; its name here is its
 * class's name, a dot, and the method's name. A file of answers has a line for each program: the name, a tab, and
 * the answer, with {@code \\ \n \r \t} and {@code \}{@code uXXXX} for what is not printable ASCII.
 *
 * <pre>
 * Answers assemble CLASSES            write the class files of the assembled programs under CLASSES
 * Answers record CLASSES FILE         run each program on this JVM and write the answers to FILE
 * Answers check CLASSES FILE          run each program on this JVM and compare with FILE
 * Answers compare FILE OTHER          compare another machine's answers (OTHER, same form) with FILE
 * Answers instructions CLASSES FILE   write to FILE which methods each instruction of JVMS chapter 6 is in
 * </pre>
 *
 * Each program is run in a class loader of its own, so that every class it uses is initialized anew, as it would
 * be on a machine that runs one program and ends. {@code record} runs them all again in one class loader and stops
 * if an answer differs: a program is not to lean on which ran before it.
 */
public final class Answers {
    static final List<String> IN_JAVA = List.of("Ints", "Longs", "Floats", "Doubles", "Conversions", "Stack", "Locals", "Jumps", "Switches", "Arrays", "Casts", "Fields",
            "Exceptions", "Calls", "Dynamic", "Constants");

    public static void main(String[] args) throws Exception {
        String what = args.length == 0 ? "" : args[0];
        if (what.equals("assemble") && args.length == 2) {
            Assembled.writeTo(Path.of(args[1]));
        } else if (what.equals("record") && args.length == 3) {
            Map<String, String> each = run(Path.of(args[1]), true), together = run(Path.of(args[1]), false);
            for (String name : each.keySet()) {
                if (!each.get(name).equals(together.get(name))) {
                    throw new IllegalStateException(name + " gives " + each.get(name) + " alone and " + together.get(name) + " after the others");
                }
            }
            write(Path.of(args[2]), each);
            System.out.println(each.size() + " answers from Java " + System.getProperty("java.vm.version") + " (" + System.getProperty("java.vm.name") + ", "
                    + System.getProperty("os.arch") + ")");
        } else if (what.equals("check") && args.length == 3) {
            System.exit(compare(read(Path.of(args[2])), run(Path.of(args[1]), true)) ? 0 : 1);
        } else if (what.equals("compare") && args.length == 3) {
            System.exit(compare(read(Path.of(args[1])), read(Path.of(args[2]))) ? 0 : 1);
        } else if (what.equals("instructions") && args.length == 3) {
            instructions(Path.of(args[1]), Path.of(args[2]));
        } else {
            System.err.println("Answers assemble CLASSES | record CLASSES FILE | check CLASSES FILE | compare FILE OTHER | instructions CLASSES FILE");
            System.exit(2);
        }
    }

    /** The classes that hold programs, with dots: those written in Java, then the assembled ones. */
    static List<String> classes() {
        List<String> names = new ArrayList<>();
        IN_JAVA.forEach(n -> names.add("programs.bytecodes." + n));
        Assembled.all().forEach(a -> names.add(a.name.replace('/', '.')));
        return names;
    }

    /** Each program's answer on this JVM; what it throws out is the answer "threw " and the exception's class. */
    static Map<String, String> run(Path classes, boolean aLoaderEach) throws Exception {
        URL[] where = {classes.toUri().toURL()};
        Map<String, String> answers = new LinkedHashMap<>();
        try (URLClassLoader shared = new URLClassLoader(where, ClassLoader.getPlatformClassLoader())) {
            for (String name : classes()) {
                TreeSet<String> programs = new TreeSet<>();
                for (Method m : shared.loadClass(name).getDeclaredMethods()) {
                    if (Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0 && m.getReturnType() == String.class) {
                        programs.add(m.getName());
                    }
                }
                for (String program : programs) {
                    try (URLClassLoader own = new URLClassLoader(where, ClassLoader.getPlatformClassLoader())) {
                        String answer;
                        try {
                            answer = (String) (aLoaderEach ? own : shared).loadClass(name).getMethod(program).invoke(null);
                        } catch (InvocationTargetException e) {
                            answer = "threw " + e.getCause().getClass().getName();
                        }
                        answers.put(name + "." + program, answer);
                    }
                }
            }
        }
        return answers;
    }

    /** Says where the second differs from the first, and what each has that the other has not; true if nothing. */
    static boolean compare(Map<String, String> recorded, Map<String, String> other) {
        int same = 0, differs = 0, absent = 0, unknown = 0;
        for (Map.Entry<String, String> e : recorded.entrySet()) {
            if (!other.containsKey(e.getKey())) {
                absent++;
                System.out.println("absent   " + e.getKey());
            } else if (String.valueOf(other.get(e.getKey())).equals(e.getValue())) {
                same++;
            } else {
                differs++;
                System.out.println("differs  " + e.getKey() + "\n           recorded: " + escaped(e.getValue()) + "\n           here:     " + escaped(other.get(e.getKey())));
            }
        }
        for (String name : other.keySet()) {
            if (!recorded.containsKey(name)) {
                unknown++;
                System.out.println("unknown  " + name);
            }
        }
        System.out.println(recorded.size() + " programs: " + same + " the same, " + differs + " differ, " + absent + " absent" + (unknown == 0 ? "" : ", and " + unknown + " that are not recorded"));
        return differs == 0 && absent == 0 && unknown == 0;
    }

    /** Which methods each instruction is in, as the class files have it, and which is in none. */
    static void instructions(Path classes, Path to) throws IOException {
        Map<Integer, TreeSet<String>> where = new TreeMap<>();
        List<Path> files;
        try (var all = Files.walk(classes)) {
            files = all.filter(p -> p.toString().endsWith(".class")).sorted().toList();
        }
        for (Path file : files) {
            String klass = classes.relativize(file).toString().replace(".class", "").replace('/', '.').replace("programs.bytecodes.", "");
            for (Map.Entry<String, byte[]> method : Instructions.codes(Files.readAllBytes(file)).entrySet()) {
                byte[] code = method.getValue();
                String name = klass + "." + method.getKey().replaceFirst("\\(.*", "");
                for (int pc = 0; pc < code.length; pc += Instructions.length(code, pc)) {
                    int op = code[pc] & 0xff;
                    where.computeIfAbsent(op, k -> new TreeSet<>()).add(name);
                    if (op == Instructions.WIDE) {
                        where.computeIfAbsent(1000 + (code[pc + 1] & 0xff), k -> new TreeSet<>()).add(name);
                    }
                }
            }
        }
        List<String> lines = new ArrayList<>(), missing = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        for (int op = 0; op < Instructions.NAMES.size(); op++) {
            numbers.add(op);
        }
        // wide stands before twelve instructions (JVMS 6.5 wide): each of them is to be in a program too.
        for (String widened : List.of("iload", "lload", "fload", "dload", "aload", "istore", "lstore", "fstore", "dstore", "astore", "ret", "iinc")) {
            numbers.add(1000 + Instructions.of(widened));
        }
        for (int op : numbers) {
            String name = op >= 1000 ? "wide " + Instructions.name(op - 1000) : op + " " + Instructions.name(op);
            TreeSet<String> in = where.getOrDefault(op, new TreeSet<>());
            if (in.isEmpty()) {
                missing.add(name);
            }
            lines.add(name + "\t" + in.size() + "\t" + String.join(" ", in.stream().limit(6).toList()) + (in.size() > 6 ? " ..." : ""));
        }
        Files.write(to, lines, StandardCharsets.UTF_8);
        System.out.println(missing.isEmpty() ? "every instruction is in a program" : "in no program: " + String.join(", ", missing));
    }

    static void write(Path file, Map<String, String> answers) throws IOException {
        List<String> lines = new ArrayList<>();
        answers.forEach((name, answer) -> lines.add(name + "\t" + escaped(answer)));
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    static Map<String, String> read(Path file) throws IOException {
        Map<String, String> answers = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int tab = line.indexOf('\t');
            if (tab < 0) {
                throw new IllegalArgumentException("no tab in: " + line);
            }
            answers.put(line.substring(0, tab), unescaped(line.substring(tab + 1)));
        }
        return answers;
    }

    static String escaped(String text) {
        if (text == null) {
            return "\\0";
        }
        StringBuilder out = new StringBuilder();
        for (char c : text.toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c >= ' ' && c < 127 ? String.valueOf(c) : String.format("\\u%04x", (int) c));
            }
        }
        return out.toString();
    }

    static String unescaped(String text) {
        if (text.equals("\\0")) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char next = text.charAt(++i);
            switch (next) {
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    out.append((char) Integer.parseInt(text.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> out.append(next);
            }
        }
        return out.toString();
    }

    private Answers() {}
}
