package nz.rd.determino;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.interp.Platform;

/** The command line: each command is one call of the API. */
public final class Main {
    private static final String USAGE = """
            determino run CLASS[#METHOD] [options]          one run, each thread going as far as it can before the next
            determino search CLASS[#METHOD] [RUNS] [options]  every outcome within RUNS runs (1,000)
            determino show FILE[@STEP]                      a run told step by step, or the world before a step
            determino show FILE[@STEP] PATH                 when a field changed, or what it holds there: Till.queue.items[2].name
            determino trace FILE                            what happened, one fact a line, for a diff
            determino snapshot FILE@STEP [STEP]             the world before a step as text for a diff, or what is otherwise at the second one
            determino fork FILE@STEP [OPTION]               the other way from there: an option that show gave, or --script

            STEP is a number, or the name that trace gives it, or end: 'lost.run@Ann 3'

            -cp PATHS         where the program's classes are, directories and jars (else: the class path)
            --on ARCH[/TIER]  a processor, as X86_64/C2 or AARCH64/C1 (else: threads take turns)
            --with WORDS      the world's imperfections: crash,timeouts,wakes,collect,clockjump,failwrite,fulldisk,heap=BYTES
            --script "ANN to FILE:LINE; BOB to end; ANN 2"   who goes how far; with search, what is open after that is tried
                              also: time passes; the power fails; when ANN passes MARK; when it has printed WORDS
            --put PATH=VALUE  with fork: something else in that field first (several: with ; between)
            --seconds N       with search: stop as well after so long
            --find OUTCOME    with search: tell the run that has this outcome
            -o FILE           keep the run (of --find, with search) in a file""";

    public static void main(String[] args) throws Exception {
        try {
            System.out.println(answer(args));
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException | AssertionError e) {
            System.err.println("determino: " + e.getMessage());
            System.exit(1);
        } catch (java.nio.file.NoSuchFileException e) {
            System.err.println("determino: there is no file " + e.getMessage());
            System.exit(1);
        }
    }

    private static int step(Run run, String word) {
        return word.equals("end") ? run.steps() : word.matches("\\d+") ? Integer.parseInt(word) : run.step(word);
    }

    static String answer(String... args) throws Exception {
        List<String> words = new ArrayList<>();
        String cp = System.getProperty("java.class.path"), on = null, with = "", find = null, out = null;
        String[] script = {}, puts = {};
        long seconds = 1_000_000;
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("-") && i + 1 == args.length) {
                throw new IllegalArgumentException(args[i] + " needs a value\n" + USAGE);
            }
            switch (args[i]) {
                case "-cp" -> cp = args[++i];
                case "--on" -> on = args[++i];
                case "--with" -> with = args[++i];
                case "--script" -> script = java.util.Arrays.stream(args[++i].split(";")).map(String::trim).toArray(String[]::new);
                case "--put" -> puts = java.util.Arrays.stream(args[++i].split(";")).map(String::trim).toArray(String[]::new);
                case "--seconds" -> seconds = Long.parseLong(args[++i]);
                case "--find" -> find = args[++i];
                case "-o" -> out = args[++i];
                default -> words.add(args[i]);
            }
        }
        String command = words.isEmpty() ? "" : words.get(0);
        int wants = switch (command) {
            case "run", "trace" -> 2;
            case "show", "snapshot" -> words.size() == 3 ? 3 : 2;
            case "search" -> Math.max(2, Math.min(3, words.size()));
            case "fork" -> script.length > 0 ? 2 : 3;
            default -> -1;
        };
        if (words.size() != wants) {
            throw new IllegalArgumentException(USAGE);
        }
        ClassLoader dirs = Code.classPath(cp);
        if (command.equals("run") || command.equals("search")) {
            String program = words.get(1).replace('.', '/');
            Code code = new Code(program.contains("#") ? program : program + "#run", List.of(), dirs);
            String[] p = on == null ? null : on.split("/");
            Setup setup = Determino.on(p == null ? Platform.sequential()
                    : Platform.hotspot(Platform.Arch.valueOf(p[0]), p.length > 1 ? Platform.Tier.valueOf(p[1]) : Platform.Tier.C2)).with(with).script(script);
            if (command.equals("run")) {
                return kept(setup.run(code), out);
            }
            Search s = setup.search(code, words.size() == 2 ? 1000 : Integer.parseInt(words.get(2)), java.time.Duration.ofSeconds(seconds), null);
            return s + (find == null ? "" : "\n\n" + kept(s.run(find), out));
        }
        String file = words.get(1);
        int at = file.lastIndexOf('@');
        String text = Files.readString(Path.of(at < 0 ? file : file.substring(0, at)));
        Run run = RunFile.read(text, RunFile.code(text, dirs));
        if (command.equals("trace")) {
            return run.trace().stripTrailing();
        }
        if (command.equals("show") && at < 0 && words.size() == 3) {
            String[] place = run.at(run.steps()).world().place(words.get(2));
            List<Run.Change> all = run.changes(place[0], place[1]);
            return all.isEmpty() ? words.get(2) + " never changed: " + run.at(run.steps()).world().field(place[0], place[1])
                    : String.join("\n", all.stream().map(Run.Change::toString).toList());
        }
        if (command.equals("show") && at < 0) {
            return run.told();
        }
        if (at < 0) {
            throw new IllegalArgumentException(command + ": which step? " + file + "@STEP");
        }
        Moment m = run.at(step(run, file.substring(at + 1)));
        if (command.equals("snapshot")) {
            return (words.size() == 2 ? m.snapshot().text() : String.join("\n", run.at(step(run, words.get(2))).snapshot().since(m.snapshot()))).stripTrailing();
        }
        if (command.equals("show") && words.size() == 3) {
            World w = m.world();
            String[] place = w.place(words.get(2));
            return words.get(2) + " = " + w.field(place[0], place[1]);
        }
        if (command.equals("fork")) {
            for (String p : puts) {
                int is = p.indexOf('=');
                if (is < 0) {
                    throw new IllegalArgumentException("--put " + p + ": PATH=VALUE");
                }
                World w = m.world();
                String[] place = w.place(p.substring(0, is).trim());
                m = m.put(place[0], place[1], as(w.field(place[0], place[1]), p.substring(is + 1).trim()));
            }
            return kept(script.length > 0 ? m.fork(script) : m.fork(Integer.parseInt(words.get(2))), out);
        }
        StringBuilder b = new StringBuilder("Before step " + m.step() + " of " + run.steps() + "\n\nThreads\n");
        World here = m.world();
        here.threads().forEach(t -> b.append("  ").append(t.name()).append(t.ended() ? "  has ended" : t.waitsFor() != null ? "  waits for " + t.waitsFor() : "")
                .append(t.where() == null ? "" : "  at " + t.where()).append(t.ended() || here.locals(t.name()).isEmpty() ? "" : "  " + here.locals(t.name())).append('\n'));
        b.append("\nFields\n");
        here.fields().forEach((name, value) -> b.append("  ").append(name).append(" = ").append(value).append('\n'));
        b.append("\nWhat could come next\n");
        List<String> could = m.choices();
        for (int i = 0; i < could.size(); i++) {
            b.append("  ").append(i).append("  ").append(could.get(i)).append('\n');
        }
        return b.toString().stripTrailing();
    }

    /** The words as a value of the kind that is there now; where that is null or a String: null, or the words. */
    private static Object as(Object now, String words) {
        return switch (now) {
            case Integer i -> (Object) Integer.valueOf(words);
            case Long l -> Long.valueOf(words);
            case Double d -> Double.valueOf(words);
            case Float f -> Float.valueOf(words);
            case Character c when words.length() == 1 -> words.charAt(0);
            case Boolean b when words.equals("true") || words.equals("false") -> words.equals("true");
            case Character c -> throw new IllegalArgumentException("not one character: " + words);
            case Boolean b -> throw new IllegalArgumentException("not true or false: " + words);
            case null, default -> words.equals("null") ? null : words;
        };
    }

    private static String kept(Run run, String file) throws Exception {
        if (file != null) {
            run.save(Path.of(file));
        }
        return run.told() + (file == null ? "" : "\n\nkept in " + file);
    }
}
