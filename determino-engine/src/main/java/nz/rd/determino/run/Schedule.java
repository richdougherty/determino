package nz.rd.determino.run;

import java.util.ArrayList;
import java.util.List;

/**
 * A run, described by its departures: the choices at which it took something other than the usual option (another
 * thread ran, a read saw an older write, a fault struck), and the machine's agents held back from outside the program
 * ({@link Hold}). Everything else about the run follows from the program, so these are enough to replay it
 * ({@link Oracle#replay}). A value: print it, keep it, replay it, or drop
 * departures from it to shrink it ({@code Scenario.shrink}).
 *
 * @param departures the run's departures, in the order taken
 * @param assumed the loops the run assumed are spins ({@link #assuming})
 * @param options the options the run was made under, on one line; null if not known (a
 *     schedule written before they were recorded, or one made by hand). For people and for a replay to compare with:
 *     the departures alone replay the run.
 * @param edition the dated set of defaults the run was made under, as text ({@code 2026-12-typical}); null if not
 *     known. A replay applies it, so the run is the same after the default has moved on
 * @param engine the engine that made the run and its schedule format ({@link #ENGINE}: {@code 0.3.0, format 1}); null
 *     if not known. A replay under another says so: a fix to the engine may have changed what the departures mean
 * @param holds the machine's agents held back from outside the program while the run had them ({@link Hold}): a
 *     replay holds them over the same stretches
 * @param unfair whether the run was made without fairness (a thread passed over for too long goes next; a search's runs are), and one made with it
 *     would have gone another way: a replay is then made without it too
 */
public record Schedule(
        List<Departure> departures,
        List<String> assumed,
        String options,
        String edition,
        String engine,
        List<Hold> holds,
        boolean unfair) {
    /** The schedule format this engine writes. */
    private static final int FORMAT = 1;
    /** This engine, as a schedule records it: its version, then its schedule format. */
    public static final String ENGINE = version() + ", format " + FORMAT;

    private static String version() {
        try (java.io.InputStream in = Schedule.class.getResourceAsStream("version.properties")) {
            if (in != null) {
                java.util.Properties p = new java.util.Properties();
                p.load(in);
                String v = p.getProperty("version", "");
                if (!v.isBlank() && !v.startsWith("${")) {
                    return v.trim();
                }
            }
        } catch (java.io.IOException e) {
            // As if not there.
        }
        return "unknown";
    }

    /**
     * One departure: a choice at which the run took something other than option 0.
     *
     * @param key where in the run the choice was
     * @param value for a choice of who steps ({@link Choice.Next}), the id of the agent that stepped; for a choice of
     *     how a step turns out ({@link Choice.Resolve}), the option's index
     * @param description what happened, for people: {@code "t1 (...) goes before t2 (...)"}
     */
    public record Departure(Choice.Key key, Object value, String description) {
        @Override
        public String toString() {
            return key + ": " + description;
        }
    }

    /**
     * A machine's agent held back in the run (a {@code Script}'s {@code holdStores} holds a
     * store buffer): not enabled at any choice from {@code from} up to, not including, {@code to}, or to the run's end
     * if {@code to} is null. Not a departure: a held agent isn't passed over, it can't step. The stretch is named by
     * choices as departures are ({@link Choice.Key}, the step after which who goes next is chosen), from the first at
     * which the agent could have stepped but for the hold to the first after that at which it could step.
     *
     * @param agent the held agent's id ({@code buffer of t.0})
     * @param description why it was held, for people
     */
    public record Hold(String agent, Choice.Key from, Choice.Key to, String description) {
        @Override
        public String toString() {
            return agent + " held from " + from + (to == null ? " to the end" : " to " + to)
                    + (description == null ? "" : ": " + description);
        }
    }

    public Schedule {
        departures = List.copyOf(departures);
        assumed = assumed == null ? List.of() : List.copyOf(assumed);
        holds = holds == null ? List.of() : List.copyOf(holds);
        if (options != null && (options.isBlank() || options.contains("\n") || options.contains("\r"))) {
            throw new IllegalArgumentException("options: one line, not blank: " + options);
        }
    }

    /** A schedule of these departures and nothing else: it assumes nothing about loops, and records nothing of the options, the edition or the engine. */
    public Schedule(List<Departure> departures) {
        this(departures, List.of(), null, null, null);
    }

    /** As the canonical constructor, of a run that fairness wouldn't have changed. */
    public Schedule(
            List<Departure> departures, List<String> assumed, String options, String edition, String engine, List<Hold> holds) {
        this(departures, assumed, options, edition, engine, holds, false);
    }

    /** As the canonical constructor, with no agents held, of a run that fairness wouldn't have changed. */
    public Schedule(
            List<Departure> departures, List<String> assumed, String options, String edition, String engine) {
        this(departures, assumed, options, edition, engine, List.of());
    }

    /** The same departures, recorded as made under {@code options} ({@link #options()}; null for not known). */
    public Schedule options(String options) {
        return new Schedule(departures, assumed, options, edition, engine, holds, unfair);
    }

    /**
     * The same departures, for a run that takes the loops {@code rules} name ({@code pkg.Class#method[n]}) for spins:
     * a run that stalled and was finished by assuming so ({@link Outcome#assumed}). Its text says so, and
     * {@code Scenario.replay} makes the same assumption.
     */
    public Schedule assuming(List<String> rules) {
        return new Schedule(departures, rules, options, edition, engine, holds, unfair);
    }

    /** This schedule without departures {@code from} (inclusive) to {@code to} (exclusive), as {@link List#subList} counts. */
    public Schedule without(int from, int to) {
        List<Departure> d = new ArrayList<>(departures.subList(0, from));
        d.addAll(departures.subList(to, departures.size()));
        return new Schedule(d, assumed, options, edition, engine, holds, unfair);
    }

    private static final String HEADER = "determino schedule 1";
    /** A comment line of {@link #text()} that gives the options; an older parser skips it as a comment. */
    private static final String OPTIONS = "# options: ";
    /** Comment lines of {@link #text()} that give the edition and the engine; an older parser skips them as comments. */
    private static final String EDITION = "# edition: ";
    /** What the edition's line was before the edition was named so: still read. */
    private static final String LEGACY_EDITION = "# anomalies: ";

    private static final String ENGINE_LINE = "# engine: ";
    /** The line of {@link #text()} that says {@link #unfair}; an older parser skips it as a comment. */
    private static final String UNFAIR = "# fairness: none";
    /** A line of {@link #text()} that names a loop the run assumed is a spin. */
    private static final String ASSUME = "assume spin ";
    /** A line of {@link #text()} that gives a {@link Hold}: {@code hold agent from agent#step to agent#step}. */
    private static final String HOLD = "hold ";

    private static final java.util.regex.Pattern HOLD_LINE =
            java.util.regex.Pattern.compile("hold (.+?) from (.+?#\\d+)(?: to (.+#\\d+))?");

    /**
     * The schedule as text that {@link #parse} reads back: a header, then a departure a line, as
     * {@code agent#step -> agent} (who stepped instead) or {@code agent#step.ordinal = option}, and after four spaces
     * and {@code #} what it was, for people; ahead of them, {@code assume spin rule} for each loop the run assumed spins
     * and {@code hold agent from agent#step to agent#step} for each {@link Hold} ({@code to} left out: to the end),
     * and first, if known, {@code # edition: ...}, {@code # engine: ...} and {@code # options: ...},
     * and {@code # fairness: none} if the run is {@link #unfair}. Agent ids may hold spaces; the last {@code #}
     * before the arrow ends one.
     */
    public String text() {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        if (edition != null) {
            sb.append(EDITION).append(edition).append('\n');
        }
        if (engine != null) {
            sb.append(ENGINE_LINE).append(engine).append('\n');
        }
        if (options != null) {
            sb.append(OPTIONS).append(options).append('\n');
        }
        if (unfair) {
            sb.append(UNFAIR).append('\n');
        }
        for (String rule : assumed) {
            sb.append(ASSUME).append(rule).append('\n');
        }
        for (Hold h : holds) {
            sb.append(HOLD).append(h.agent()).append(" from ").append(h.from());
            if (h.to() != null) {
                sb.append(" to ").append(h.to());
            }
            if (h.description() != null) {
                sb.append(DESCRIBED).append(oneLine(h.description()));
            }
            sb.append('\n');
        }
        for (Departure d : departures) {
            Choice.Key k = d.key();
            sb.append(k.agent()).append('#').append(k.step());
            if (k.ordinal() >= 0) {
                sb.append('.').append(k.ordinal()).append(" = ").append(d.value());
            } else {
                sb.append(" -> ").append(d.value());
            }
            if (d.description() != null) {
                sb.append(DESCRIBED).append(oneLine(d.description()));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** {@code description} on one line, whatever ends its lines: {@link #parse} splits the text at every kind of line end. */
    private static String oneLine(String description) {
        return description.replaceAll("\\R", " ");
    }

    private static final java.util.regex.Pattern DESCRIPTION = java.util.regex.Pattern.compile("(\t| {2,})# ");

    /**
     * What {@link #text()} puts between a line and its description: spaces, as a JUnit text block and a terminal show
     * it, so that the one-line form has no tab in it. {@link #parse} reads a tab there too (text written before).
     */
    private static final String DESCRIBED = "    # ";

    /**
     * Reads {@link #text()}'s form back: blank lines and lines starting with {@code #} are skipped, but for the first
     * {@code # options:} line, which gives {@link #options()} (none: null, as in text written before it was).
     */
    public static Schedule parse(String text) {
        List<Departure> out = new ArrayList<>();
        List<String> assumed = new ArrayList<>();
        List<Hold> holds = new ArrayList<>();
        String options = null;
        String edition = null;
        String engine = null;
        boolean unfair = false;
        String[] lines = text.split("\\R");
        int n = 0;
        for (String raw : lines) {
            n++;
            String line = raw.strip();
            if (options == null
                    && out.isEmpty() // The header's, before the first departure: a note after them is a note.
                    && line.startsWith(OPTIONS.strip())
                    && !line.substring(OPTIONS.strip().length()).isBlank()) {
                options = line.substring(OPTIONS.strip().length()).strip();
                continue;
            }
            if (edition == null && line.startsWith(EDITION) && out.isEmpty()) {
                edition = line.substring(EDITION.length()).strip();
                continue;
            } else if (edition == null && line.startsWith(LEGACY_EDITION) && out.isEmpty()) {
                edition = line.substring(LEGACY_EDITION.length()).strip();
                continue;
            }
            if (engine == null && line.startsWith(ENGINE_LINE) && out.isEmpty()) {
                engine = line.substring(ENGINE_LINE.length()).strip();
                continue;
            }
            if (line.equals(UNFAIR)) {
                unfair = true;
                continue;
            }
            if (line.isEmpty() || line.startsWith("#") || line.equals(HEADER)) {
                continue;
            }
            if (line.startsWith("determino schedule ")) {
                throw new IllegalArgumentException("line " + n + ": '" + line + "': a format this determino doesn't"
                        + " read (it reads '" + HEADER + "'); written by a newer determino?");
            }
            if (line.startsWith(ASSUME)) {
                assumed.add(line.substring(ASSUME.length()).strip());
                continue;
            }
            // A description follows two or more spaces (text() writes four), or a tab (text written before), then "# ".
            java.util.regex.Matcher comment = DESCRIPTION.matcher(raw);
            boolean described = comment.find();
            String description = described ? raw.substring(comment.end()) : null;
            String body = (described ? raw.substring(0, comment.start()) : raw).strip();
            if (line.startsWith(HOLD)) {
                java.util.regex.Matcher m = HOLD_LINE.matcher(body);
                if (!m.matches()) {
                    throw new IllegalArgumentException(
                            "line " + n + ": not 'hold agent from agent#step [to agent#step]': " + raw);
                }
                holds.add(new Hold(m.group(1), key(m.group(2)), m.group(3) == null ? null : key(m.group(3)), description));
                continue;
            }
            boolean next = body.contains(" -> ");
            int sep = next ? body.indexOf(" -> ") : body.lastIndexOf(" = ");
            if (sep < 0) {
                throw new IllegalArgumentException(
                        "line " + n + ": neither 'agent#step -> agent' nor 'agent#step.n = option': " + raw);
            }
            String key = body.substring(0, sep);
            String value = body.substring(sep + (next ? 4 : 3));
            int hash = key.lastIndexOf('#');
            if (hash <= 0) {
                throw new IllegalArgumentException("line " + n + ": no agent#step in " + raw);
            }
            String agent = key.substring(0, hash);
            String at = key.substring(hash + 1);
            int dot = at.indexOf('.');
            try {
                long step = Long.parseLong(dot < 0 ? at : at.substring(0, dot));
                int ordinal = dot < 0 ? -1 : Integer.parseInt(at.substring(dot + 1));
                if (next != (ordinal < 0)) {
                    throw new IllegalArgumentException(
                            "line " + n + ": an ordering departure has no ordinal, an outcome one has: " + raw);
                }
                int option = next ? 0 : Integer.parseInt(value);
                if (option < 0) {
                    throw new IllegalArgumentException("line " + n + ": an option is 0 or more: " + raw);
                }
                out.add(new Departure(
                        new Choice.Key(agent, step, ordinal), next ? value : (Object) option, description));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("line " + n + ": " + e.getMessage() + " in " + raw);
            }
        }
        return new Schedule(
                out,
                assumed,
                options,
                edition == null || edition.isEmpty() ? null : edition,
                engine == null || engine.isEmpty() ? null : engine,
                holds,
                unfair);
    }

    /** {@code agent#step}, a choice of who goes next. */
    private static Choice.Key key(String text) {
        int hash = text.lastIndexOf('#');
        return new Choice.Key(text.substring(0, hash), Long.parseLong(text.substring(hash + 1)), -1);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(
                departures.size() + " departure(s)" + (assumed.isEmpty() ? "" : ", assuming spins at " + assumed)
                        + (options == null ? "" : ", under " + options) + (unfair ? ", without fairness" : ""));
        for (Hold h : holds) {
            sb.append("\n  ").append(h);
        }
        for (Departure d : departures) {
            sb.append("\n  ").append(d);
        }
        return sb.toString();
    }
}
