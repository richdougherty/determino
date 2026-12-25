package nz.rd.determino;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * How things stood at a moment, as a value that no longer changes: text, one fact a line, in a fixed order and by names from the program.
 *
 * <p>{@link #lines} has what a reader of the program knows: where each thread is, its local variables, the static fields of the
 * program's classes, every object that can be reached from those, also a collection's inside, stores that haven't reached memory, and what
 * was printed. All the rest (the JDK's own objects, the machine's) is in {@link #everything}, from which these lines are made.
 */
public final class Snapshot {
    private final Map<String, String> facts;
    private final List<String> everything;
    private final int step;

    private Snapshot(int step, Map<String, String> facts, List<String> everything) {
        this.step = step;
        this.facts = facts;
        this.everything = everything;
    }

    static Snapshot of(int step, Machine vm, Code code) {
        List<String> all = Look.lines(vm);
        return new Snapshot(step, new Teller(all, Look.threads(vm), code).facts(), all);
    }

    /** The step before which this is. */
    public int step() {
        return step;
    }

    /** What a reader of the program knows, each {@code name = value}. */
    public List<String> lines() {
        return facts.entrySet().stream().map(e -> e.getKey() + " = " + e.getValue()).toList();
    }

    /** The whole state, each line {@code where/name = value} in the machine's words: two worlds are the same just when these are. */
    public List<String> everything() {
        return everything;
    }

    /**
     * What is otherwise here than it was there: {@code "Till.balance: 100 -> 70"}, {@code "Till.last: null, now gone"}. Empty where a reader
     * of the program would see no difference; the machine's own state may differ all the same.
     */
    public List<String> since(Snapshot earlier) {
        List<String> all = new ArrayList<>();
        facts.forEach((name, value) -> {
            String was = earlier.facts.get(name);
            if (was == null) {
                all.add(name + ": now " + value);
            } else if (!was.equals(value)) {
                all.add(name + ": " + was + " -> " + value);
            }
        });
        earlier.facts.forEach((name, was) -> {
            if (!facts.containsKey(name)) {
                all.add(name + ": " + was + ", now gone");
            }
        });
        return all;
    }

    /** For a file, and a diff of two. */
    public String text() {
        return "determino snapshot 1\n" + String.join("\n", lines()) + "\n# not here: the JDK's own objects and the machine's; everything() has them\n";
    }

    @Override
    public String toString() {
        return text();
    }

    /** Makes a reader's lines out of the machine's. */
    private static final class Teller {
        private static final Pattern NAMED = Pattern.compile("(object \\w+ |class |thread \\d+/frame \\d+ )(.+)/(class|name|method) = \"(.+)\"");
        private static final Set<String> BOXES = Set.of("Integer", "Long", "Short", "Byte", "Character", "Boolean", "Float", "Double");

        /** For each object, class and frame, what the machine says of it. */
        private final Map<String, Map<String, String>> of = new HashMap<>();
        private final Map<String, String> classOf = new HashMap<>();
        private final Map<String, String> all = new TreeMap<>();
        private final List<Look.Thread> threads;
        private final Code code;
        private final Map<String, ClassNode> classes = new HashMap<>();
        private final Map<String, String> facts = new LinkedHashMap<>();
        private final ArrayDeque<String> todo = new ArrayDeque<>();
        private final Set<String> met = new HashSet<>();

        Teller(List<String> lines, List<Look.Thread> threads, Code code) {
            this.threads = threads;
            this.code = code;
            // The name of a class or method has slashes too: these lines say where it ends.
            Map<String, String> starts = new HashMap<>();
            for (String l : lines) {
                Matcher m = NAMED.matcher(l);
                if (m.matches() && m.group(2).equals(m.group(4))) {
                    String key = m.group(1).trim();
                    key = key.startsWith("class") ? "class " + m.group(2) : key;
                    starts.put(m.group(1) + m.group(2) + "/", key);
                    classOf.put(key, m.group(2));
                }
            }
            for (String l : lines) {
                int is = l.indexOf(" = ");
                String name = l.substring(0, is), value = l.substring(is + 3);
                all.put(name, value);
                for (int slash = name.lastIndexOf('/'); slash > 0; slash = name.lastIndexOf('/', slash - 1)) {
                    String key = starts.get(name.substring(0, slash + 1));
                    if (key != null) {
                        of.computeIfAbsent(key, k -> new LinkedHashMap<>()).put(name.substring(slash + 1), value);
                        break;
                    }
                }
            }
        }

        Map<String, String> facts() {
            for (Look.Thread t : threads) {
                String who = who(t);
                facts.put(who, t.ended() ? "has ended" : (t.waitsFor() != null ? "waits for " + t.waitsFor() + (t.where() == null ? "" : ", ") : "") + (t.where() == null ? "" : "at " + t.where()));
                locals(t);
            }
            classOf.keySet().stream().filter(k -> k.startsWith("class ")).sorted().forEach(this::statics);
            while (!todo.isEmpty()) {
                object(todo.poll());
            }
            all.forEach(this::unfinished);
            facts.put("printed", quoted(unquoted(all.getOrDefault("machine/output", "\"\""))));
            return facts;
        }

        /** Two threads may have one name. */
        private String who(Look.Thread t) {
            return threads.stream().filter(o -> o.name().equals(t.name())).count() == 1 ? t.name() : t.name() + "#" + t.id();
        }

        private void locals(Look.Thread t) {
            String at = "thread " + t.id() + "/frame ";
            Map<String, Integer> depth = new HashMap<>();
            for (int i = 0; classOf.containsKey(at + i); i++) {
                String method = classOf.get(at + i);
                Map<String, String> frame = of.get(at + i);
                String owner = method.substring(0, method.lastIndexOf('.', method.indexOf('('))), name = method.substring(owner.length() + 1, method.indexOf('('));
                if (ofTheJdk(owner)) {
                    continue;
                }
                int turn = depth.merge(method, 1, Integer::sum);
                String in = who(t) + ", " + simple(owner) + "." + name + (turn == 1 ? "" : "#" + turn) + ": ";
                MethodNode m = node(owner) == null ? null : node(owner).methods.stream().filter(x -> method.endsWith("." + x.name + x.desc)).findFirst().orElse(null);
                if (m == null || m.localVariables == null) {
                    continue;
                }
                int pc = Integer.parseInt(frame.get("pc")) - (frame.get("in a call").equals("true") ? 1 : 0);
                for (LocalVariableNode v : m.localVariables.stream().sorted(java.util.Comparator.comparingInt(v -> v.index)).toList()) {
                    if (m.instructions.indexOf(v.start) <= pc && pc < m.instructions.indexOf(v.end)) {
                        facts.put(in + v.name, value(frame.get("local " + v.index), v.desc));
                    }
                }
            }
        }

        private void statics(String key) {
            String c = classOf.get(key);
            if (ofTheJdk(c) || c.startsWith("[") || "NOT".equals(of.get(key).get("initialized"))) {
                return;
            }
            of.get(key).forEach((name, v) -> {
                if (name.startsWith("static ") && !name.equals("static $assertionsDisabled") && !name.equals("static serialVersionUID")) {
                    facts.put(simple(c) + "." + name.substring(7), value(v, desc(c, name.substring(7))));
                }
            });
        }

        private void object(String id) {
            Map<String, String> o = of.get("object " + id);
            String name = called(id), c = classOf.get("object " + id);
            if (c.startsWith("[")) {
                String desc = c.substring(1);
                int length = Integer.parseInt(o.get("length"));
                facts.put(name + ".length", "" + length);
                String hex = o.getOrDefault("elements/#0", "");
                if (desc.equals("B")) {
                    facts.put(name + " in hex", hex);
                    return;
                }
                for (int i = 0; i < length; i++) {
                    String v = desc.equals("Z") ? value(hex.substring(2 * i, 2 * i + 2).equals("00") ? "0" : "1", desc) : element(o.get("elements/#" + i), desc);
                    if (length <= 64 || !Set.of("null", "0", "false", "'\\u0000'").contains(v)) { // of a long array only what isn't as it was made
                        facts.put(name + "[" + i + "]", v);
                    }
                }
            } else {
                o.forEach((field, v) -> {
                    if (field.startsWith("field ")) {
                        facts.put(name + "." + field.substring(6), value(v, desc(c, field.substring(6))));
                    }
                });
            }
            if (o.getOrDefault("monitor owner", "null").startsWith("thread")) {
                facts.put("the lock of " + name, "held by " + value(o.get("monitor owner"), ""));
            }
        }

        /** The machine tells the numbers of an array as they are, a float's and a double's by their bits. */
        private String element(String v, String desc) {
            return switch (desc) {
                case "J" -> v;
                case "F" -> "" + Float.intBitsToFloat(Integer.parseInt(v));
                case "D" -> "" + Double.longBitsToDouble(Long.parseLong(v));
                default -> value(v, desc);
            };
        }

        /** An access that a processor has begun and not finished. */
        private void unfinished(String key, String kind) {
            Matcher m = Pattern.compile("(memory/thread (\\d+)/access (\\d+)/)(store|load)").matcher(key);
            if (!m.matches() || kind.equals("null") || !all.containsKey(m.group(1) + "holder")) {
                return;
            }
            String place = place(all.get(m.group(1) + "holder"), Integer.parseInt(all.get(m.group(1) + "index")));
            facts.put(who(threads.get(Integer.parseInt(m.group(2)))) + "'s " + m.group(4) + (m.group(4).equals("store") ? " to " : " of ") + place + ", not finished (" + m.group(3) + ")",
                    m.group(4).equals("store") ? value(all.getOrDefault(m.group(1) + "value", "?"), "") : "?");
        }

        private String place(String holder, int index) {
            String c = holder.startsWith("class ") ? holder.substring(6) : classOf.get(holder.replaceFirst("(object \\w+) .*", "$1"));
            String name = holder.startsWith("class ") ? simple(c) : value(holder, "");
            if (c == null || c.startsWith("[")) {
                return name + "[" + index + "]";
            }
            List<String> fields = new ArrayList<>();
            for (ClassNode n = node(c); n != null; n = holder.startsWith("class ") || n.superName == null ? null : node(n.superName)) {
                boolean statics = holder.startsWith("class ");
                fields.addAll(0, n.fields.stream().filter(f -> ((f.access & Opcodes.ACC_STATIC) != 0) == statics).map(f -> f.name).toList());
            }
            return index < fields.size() ? name + "." + fields.get(index) : name + " at " + index;
        }

        /** A value in the words of the program; an object it leads to is told too. */
        private String value(String v, String desc) {
            if (v == null) {
                return "?";
            }
            if (v.startsWith("object ")) {
                String id = v.split(" ")[1], c = classOf.get("object " + id);
                if (c == null) {
                    return v;
                }
                String text = plain(id, c);
                if (text != null) {
                    return text;
                }
                if (met.add(id) && !c.equals("java/lang/Class")) {
                    todo.add(id);
                }
                return called(id);
            }
            if (v.matches("thread \\d+")) {
                return who(threads.get(Integer.parseInt(v.substring(7))));
            }
            if (v.startsWith("not yet known")) {
                return Look.NOT_KNOWN_YET;
            }
            return switch (desc) {
                case "Z" -> v.equals("0") ? "false" : "true";
                case "C" -> "'" + escaped("" + (char) Integer.parseInt(v)) + "'";
                case "J", "F", "D" -> v.substring(0, v.length() - 1);
                default -> v;
            };
        }

        /** What is read as a value and not as an object: a String, a boxed number; and a thread, by its name. Else null. */
        private String plain(String id, String c) {
            Map<String, String> o = of.get("object " + id);
            if (c.equals("java/lang/String")) {
                String bytes = o.get("field value");
                Map<String, String> array = bytes == null || bytes.equals("null") ? null : of.get("object " + bytes.split(" ")[1]);
                return array == null ? null : quoted(new String(HexFormat.of().parseHex(array.getOrDefault("elements/#0", "")),
                        o.get("field coder").equals("0") ? java.nio.charset.StandardCharsets.ISO_8859_1 : java.nio.charset.StandardCharsets.UTF_16LE));
            }
            if (c.startsWith("java/lang/") && BOXES.contains(c.substring(10))) {
                return value(o.get("field value"), desc(c, "value"));
            }
            String thread = null;
            for (Look.Thread t : threads) {
                String its = all.get("thread " + t.id() + "/its Thread object");
                if (its != null && its.startsWith("object " + id + " ")) {
                    thread = "Thread \"" + t.name() + "\"";
                }
            }
            return thread;
        }

        private String called(String id) {
            return simple(classOf.get("object " + id)) + "@" + id;
        }

        private static String simple(String c) {
            String name = c.startsWith("[") ? org.objectweb.asm.Type.getType(c).getClassName() : c.replace('/', '.');
            return name.substring(name.lastIndexOf('.') + 1);
        }

        private static boolean ofTheJdk(String c) {
            return new Look.At(c.replace('/', '.'), "", null, -1).ofTheJdk();
        }

        private String desc(String c, String field) {
            for (ClassNode n = node(c); n != null; n = n.superName == null ? null : node(n.superName)) {
                for (FieldNode f : n.fields) {
                    if (f.name.equals(field)) {
                        return f.desc;
                    }
                }
            }
            return "";
        }

        private ClassNode node(String c) {
            return classes.computeIfAbsent(c, k -> {
                byte[] file = code.file(k + ".class");
                try (java.io.InputStream in = file != null ? new java.io.ByteArrayInputStream(file) : ClassLoader.getSystemResourceAsStream(k + ".class")) {
                    if (in == null) {
                        return null;
                    }
                    ClassNode n = new ClassNode();
                    new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_FRAMES); // as the machine reads them: a frame's pc counts these
                    return n;
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
        }

        private static String unquoted(String s) {
            return s.length() < 2 ? "" : s.substring(1, s.length() - 1);
        }

        private static String quoted(String s) {
            return "\"" + escaped(s) + "\"";
        }

        private static String escaped(String s) {
            StringBuilder b = new StringBuilder();
            for (char c : RunFile.escaped(s).toCharArray()) {
                b.append(c < 32 ? "\\u%04x".formatted((int) c) : "" + c);
            }
            return b.toString();
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Snapshot s && everything.equals(s.everything);
    }

    @Override
    public int hashCode() {
        return Objects.hash(everything);
    }
}
