package nz.rd.determino;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import nz.rd.determino.interp.Referee;
import nz.rd.determino.interp.sched.Recording;

/**
 * A run as text: a start and its choices, a line each. First what it needs (the version of this format, the JDK, the platform,
 * the world, the program and a digest of each of its classes), then how it ended, then what was decided. A reader refuses
 * a kind of line it doesn't know, so that a later version may add some.
 * Four digits for each step let it stop at the first that is another one: see {@link Seen}.
 */
final class RunFile {
    private static final String FIRST = "determino run 1";
    /** Starts the same text packed into one line. */
    private static final String PACKED = "run1:";

    /** Which interpreter this is: a digest of its classes, or of nothing it can be compared by. */
    private static final String INTERPRETER = interpreter();

    private RunFile() {}

    private static String interpreter() {
        try {
            java.nio.file.Path from = java.nio.file.Path.of(Referee.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            boolean dir = java.nio.file.Files.isDirectory(from);
            MessageDigest all = MessageDigest.getInstance("SHA-256");
            try (java.nio.file.FileSystem jar = dir ? null : java.nio.file.FileSystems.newFileSystem(from);
                    java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(dir ? from : jar.getPath("/"))) {
                for (java.nio.file.Path p : files.filter(f -> f.toString().endsWith(".class")).sorted(java.util.Comparator.comparing(f -> f.getFileName().toString())).toList()) {
                    all.update(java.nio.file.Files.readAllBytes(p));
                }
            }
            return HexFormat.of().formatHex(all.digest(), 0, 8);
        } catch (java.net.URISyntaxException | java.io.IOException | NoSuchAlgorithmException | RuntimeException e) {
            return "unknown-" + java.util.UUID.randomUUID();
        }
    }

    static String write(Setup setup, Code code, Recording recording, List<Put> puts, String outcome, List<String> classes, Seen seen) {
        List<String> all = new ArrayList<>(List.of(FIRST, "jdk " + Runtime.version()));
        all.addAll(setup.lines());
        all.add("program " + code.entry());
        for (Object a : code.arguments()) {
            all.add("argument " + words(a));
        }
        for (String c : classes) {
            if (code.classFile(c) != null) {
                all.add("class " + digest(code, c) + " " + c);
            }
        }
        for (Put p : puts) {
            all.add("put " + p.step() + " " + p.className() + " " + p.path() + " " + words(p.value()));
        }
        all.add("outcome " + escaped(outcome));
        all.add("seen " + Seen.VERSION + " " + String.join(" ", seen.digits));
        all.add("states " + INTERPRETER + " " + String.join(" ", seen.worlds));
        all.addAll(recording.lines());
        return String.join("\n", all) + "\n";
    }

    /** The run, made again now; {@code code}: where its program is. Says what has changed if it can't be. */
    static Run read(String text, Code code) {
        List<String> rest = new ArrayList<>(unpack(text).lines().toList());
        if (!rest.remove(0).equals(FIRST)) {
            throw new IllegalArgumentException("not a run, or one written by a later version: it must start with \"" + FIRST + "\"");
        }
        String jdk = take(rest, "jdk ").get(0).substring(4);
        Setup setup = Setup.ofLines(take(rest, "platform ").get(0), take(rest, "world").get(0));
        List<String> changed = new ArrayList<>();
        if (!jdk.equals(Runtime.version().toString())) {
            changed.add("it was made on JDK " + jdk + ", this is " + Runtime.version());
        }
        String[] states = take(rest, "states ").get(0).split(" ");
        if (!states[1].equals(INTERPRETER)) {
            changed.add("another build of the interpreter wrote it");
        }
        String program = take(rest, "program ").get(0).substring(8);
        if (!program.equals(code.entry())) {
            changed.add("it is a run of " + program + ", not of " + code.entry());
        }
        take(rest, "argument ");
        List<Object> given = code(text, null).arguments();
        if (!given.equals(code.arguments())) {
            changed.add("it was given " + given + ", now " + code.arguments());
        }
        for (String line : take(rest, "class ")) {
            String[] w = line.split(" ");
            if (code.classFile(w[2]) == null) {
                changed.add(w[2] + " isn't there");
            } else if (!digest(code, w[2]).equals(w[1])) {
                changed.add(w[2] + " is another version");
            }
        }
        String outcome = take(rest, "outcome ").get(0).substring(8);
        String[] seen = take(rest, "seen ").get(0).split(" ");
        List<Put> puts = new ArrayList<>();
        for (String line : take(rest, "put ")) {
            String[] w = line.split(" ", 5);
            puts.add(new Put(Integer.parseInt(w[1]), w[2], w[3], argument(w[4])));
        }
        Recording recording = Recording.ofLines(rest);
        // Digits made in another way can't be compared: then only the choices and the outcome are.
        Seen compared = new Seen(recording, seen[1].equals("" + Seen.VERSION) ? List.of(seen).subList(2, seen.length) : null,
                states[1].equals(INTERPRETER) ? List.of(states).subList(2, states.length) : null);
        String why = changed.isEmpty() ? "" : "\nWhat has changed: " + String.join("; ", changed);
        Referee.Run made;
        try {
            made = setup.referee(code).watched(code.entry(), recording, Put.before(puts, compared));
            compared.ended();
        } catch (Recording.Mismatch | IllegalArgumentException | IllegalStateException e) {
            throw new IllegalStateException(e.getMessage() + why, e);
        }
        if (!escaped(made.outcome()).equals(outcome)) {
            throw new IllegalStateException("the run ends otherwise now: " + made.outcome() + ", and it was " + outcome + why);
        }
        return new Run(setup, code, new Referee.Made(made, recording), List.copyOf(puts));
    }

    /** The program that a run is of, its classes to be found by {@code classes}. */
    static Code code(String text, ClassLoader classes) {
        List<String> lines = new ArrayList<>(unpack(text).lines().toList());
        List<Object> given = new ArrayList<>();
        take(lines, "argument ").forEach(l -> given.add(argument(l.substring("argument ".length()))));
        return new Code(take(lines, "program ").get(0).substring(8), java.util.Collections.unmodifiableList(given), classes);
    }

    private static String words(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName() + " " + escaped(value.toString());
    }

    private static Object argument(String words) {
        String[] w = words.split(" ", 2);
        return switch (w[0]) {
            case "null" -> null;
            case "String" -> unescaped(w[1]);
            case "Character" -> unescaped(w[1]).charAt(0);
            case "Boolean" -> Boolean.valueOf(w[1]);
            case "Integer" -> Integer.valueOf(w[1]);
            case "Long" -> Long.valueOf(w[1]);
            case "Short" -> Short.valueOf(w[1]);
            case "Byte" -> Byte.valueOf(w[1]);
            case "Float" -> Float.valueOf(w[1]);
            case "Double" -> Double.valueOf(w[1]);
            default -> throw new IllegalArgumentException("no argument: " + words);
        };
    }

    static String escaped(String s) {
        return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unescaped(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c != '\\' ? c : switch (s.charAt(++i)) {
                case 'n' -> '\n';
                case 'r' -> '\r';
                default -> '\\';
            });
        }
        return b.toString();
    }

    private static List<String> take(List<String> lines, String start) {
        List<String> taken = lines.stream().filter(l -> l.startsWith(start)).toList();
        if (taken.isEmpty() && !start.equals("class ") && !start.equals("argument ") && !start.equals("put ")) {
            throw new IllegalArgumentException("a run without its line \"" + start.trim() + "\"");
        }
        lines.removeIf(l -> l.startsWith(start));
        return taken;
    }

    static String pack(String text) {
        Deflater d = new Deflater(9);
        d.setInput(text.getBytes(StandardCharsets.UTF_8));
        d.finish();
        byte[] out = new byte[text.length() * 4 + 100];
        int n = d.deflate(out);
        d.end();
        return PACKED + Base64.getUrlEncoder().withoutPadding().encodeToString(java.util.Arrays.copyOf(out, n));
    }

    private static String unpack(String text) {
        if (!text.startsWith(PACKED)) {
            return text;
        }
        Inflater i = new Inflater();
        i.setInput(Base64.getUrlDecoder().decode(text.trim().substring(PACKED.length())));
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        byte[] some = new byte[8192];
        try {
            while (!i.finished()) {
                int n = i.inflate(some);
                if (n == 0 && (i.needsInput() || i.needsDictionary())) {
                    throw new IllegalArgumentException("a part of the run's line is missing");
                }
                all.write(some, 0, n);
            }
        } catch (java.util.zip.DataFormatException e) {
            throw new IllegalArgumentException("not a run's line", e);
        } finally {
            i.end();
        }
        return all.toString(StandardCharsets.UTF_8);
    }

    private static String digest(Code code, String className) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.classFile(className)), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The first two bytes of the content's digest, as a number. */
    static int digits(String content) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
            return (d[0] & 0xff) << 8 | (d[1] & 0xff);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
