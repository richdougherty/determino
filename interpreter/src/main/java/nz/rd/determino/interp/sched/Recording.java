package nz.rd.determino.interp.sched;

import java.util.ArrayList;
import java.util.List;

/**
 * One run, written down so that it can be made again without the search that made it. A script (see {@link Trace}) can't
 * be: it counts among the steps that were not asleep in that search, between the accesses to the places loud there. This
 * names for each step its doer, and keeps the loud places and the stores that were on offer as promises.
 *
 * @param open whether choices were open from the start: false if the program marks the stretch to search
 */
public record Recording(List<Taken> taken, Places places, Promises promises, boolean open) {
    /**
     * One thing decided. A step of the scheduler's has kind "step" and in {@code who} its doer's name; any other choice
     * has the number of its options and the one taken.
     */
    public record Taken(String kind, long who, int of, int picked) {
        static Taken step(long who) {
            return new Taken("step", who, 0, 0);
        }

        /** The last of a run that goes round for ever: it is back where it was before step {@code from}. */
        public static Taken round(int from) {
            return new Taken("round", 0, 0, from);
        }

        @Override
        public String toString() {
            return kind.equals("step") ? "a step by " + Long.toHexString(who) : kind.equals("round") ? "back where it was before step " + picked : kind + " " + picked + " of " + of;
        }
    }

    /** The run made again is not the one written down: the program, the interpreter or the platform is another. */
    public static final class Mismatch extends RuntimeException {
        public final int at;

        Mismatch(int at, String what) {
            super("not the run that was written down, from its choice " + at + ": " + what);
            this.at = at;
        }
    }

    /** The run has come to its end by coming back to where it was. */
    public static final class Round extends RuntimeException {
        Round() {
            super("back where it was", null, false, false);
        }
    }

    /** The step before which the run was where it is after its last one, so that the steps between could come again and again; -1: it ended. */
    public int roundFrom() {
        Taken end = taken.isEmpty() ? null : taken.get(taken.size() - 1);
        return end != null && end.kind.equals("round") ? end.picked : -1;
    }

    /** Nothing decided yet: every place is loud, and no promises are on offer. */
    public static final Recording EMPTY = new Recording(List.of(), Places.ALL_LOUD, Promises.NONE, true);

    /** How many scheduled steps it has. */
    public int steps() {
        return (int) taken.stream().filter(t -> t.kind.equals("step")).count();
    }

    /**
     * Follows the recording to its end, and stops at the first thing that differs. Or leaves it at a step, for another
     * of the steps that could come there; from then on whoever took a step goes on for as long as they can, then the first
     * who can.
     */
    public final class Follow implements Chooser {
        private final int leaveAt;
        private final int pick;
        private int steps;
        private boolean left;
        private long last;
        private final List<Taken> made = new ArrayList<>();

        /** Who chooses once it has left; null: whoever took a step goes on. */
        private final Chooser then;

        private Follow(int leaveAt, int pick, Chooser then) {
            this.leaveAt = leaveAt;
            this.pick = pick;
            this.then = then;
        }

        /** The run as this made it. */
        public Recording recording() {
            return new Recording(List.copyOf(made), places, promises, Recording.this.open);
        }

        private int at;
        private boolean open = Recording.this.open;

        private Taken take(String found) {
            if (at == taken.size()) {
                throw new Mismatch(at, "it had ended, and now there is " + found);
            }
            return taken.get(at++);
        }

        /** What is offered at the step being picked, for the chooser that goes on after the recording. */
        private List<Offer> offered;

        @Override
        public int pick(List<Offer> offers) {
            offered = offers;
            try {
                return Chooser.super.pick(offers);
            } finally {
                offered = null;
            }
        }

        @Override
        public int next(List<Long> actors) {
            if (left || steps++ == leaveAt) {
                int i = then != null ? (offered != null ? then.pick(offered) : then.next(actors)) : left ? Math.max(0, actors.indexOf(last)) : pick;
                left = true;
                if (i >= actors.size()) {
                    throw new IllegalArgumentException("no option " + i + ": " + actors.size() + " steps could come here");
                }
                last = actors.get(i);
                made.add(Taken.step(last));
                return i;
            }
            Taken t = take("a step");
            if (t.kind.equals("round")) {
                made.add(t);
                throw new Round();
            }
            int i = t.kind.equals("step") ? actors.indexOf(t.who) : -1;
            if (i < 0) {
                throw new Mismatch(at - 1, "it was " + t + ", and now there can be only a step by one of " + actors.stream().map(Long::toHexString).toList());
            }
            made.add(t);
            return i;
        }

        @Override
        public int choose(String kind, int n) {
            if (left) {
                int i = then != null && open ? then.choose(kind, n) : 0;
                made.add(new Taken(kind, 0, open ? n : 1, i));
                return i;
            }
            Taken t = take(kind + " of " + n);
            if (!t.kind.equals(kind) || (open && t.of != n)) {
                throw new Mismatch(at - 1, "it was " + t + ", and now it is " + kind + " of " + n);
            }
            made.add(t);
            return t.picked;
        }

        @Override
        public void open(boolean open) {
            this.open = open;
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        /** To be called when the run has ended. */
        public void ended() {
            if (!left && at < taken.size()) {
                throw new Mismatch(at, "it went on with " + taken.get(at) + ", and now it has ended");
            }
        }
    }

    public Follow follow() {
        return new Follow(-1, 0, null);
    }

    /** Follows to before step {@code step} (counted from 0) and takes option {@code pick} there. */
    public Follow leave(int step, int pick) {
        return new Follow(step, pick, null);
    }

    /** Follows to before step {@code step}, and from there {@code then} chooses. */
    public Follow leave(int step, Chooser then) {
        return new Follow(step, 0, then);
    }

    // ---- as text ----

    /**
     * As lines of text, one for each thing decided: {@code step <doer>} or {@code choose <picked>/<of> <kind>}, and last perhaps {@code round <step>}; before them the
     * loud places, what else the search found that decides which steps there are (the JDK's classes initialized
     * early, whether a thread interns strings) and the promises. Whoever reads them refuses a line of a kind they don't know.
     */
    public List<String> lines() {
        List<String> all = new ArrayList<>();
        all.add("open " + open);
        all.add("loud " + (places.words() == null ? "everywhere" : String.join(" ", places.words())));
        if (places.words() != null && !places.earlyWords().isEmpty()) {
            all.add("early " + String.join(" ", places.earlyWords()));
        }
        if (places.words() != null && places.interns()) {
            all.add("interns");
        }
        for (Promises.Store s : promises.offered()) {
            all.add("promise " + Long.toHexString(s.thread()) + " " + Long.toHexString(s.holder()) + " " + s.index() + " " + word(s.value()));
        }
        for (Taken t : taken) {
            all.add(t.kind.equals("step") ? "step " + Long.toHexString(t.who) : t.kind.equals("round") ? "round " + t.picked : "choose " + t.picked + "/" + t.of + " " + t.kind);
        }
        return all;
    }

    public static Recording ofLines(List<String> lines) {
        boolean open = true;
        List<String> loud = null; // every place
        List<String> early = List.of();
        boolean interns = false;
        List<Promises.Store> stores = new ArrayList<>();
        List<Taken> taken = new ArrayList<>();
        for (String line : lines) {
            String[] w = line.split(" ");
            switch (w[0]) {
                case "open" -> open = Boolean.parseBoolean(w[1]);
                case "loud" -> loud = w.length > 1 && w[1].equals("everywhere") ? null : List.of(w).subList(1, w.length);
                case "early" -> early = List.of(w).subList(1, w.length);
                case "interns" -> interns = true;
                case "promise" -> stores.add(new Promises.Store(hex(w[1]), hex(w[2]), Integer.parseInt(w[3]), value(w[4])));
                case "step" -> taken.add(Taken.step(hex(w[1])));
                case "round" -> taken.add(Taken.round(Integer.parseInt(w[1])));
                case "choose" -> {
                    String[] pickedOf = w[1].split("/");
                    taken.add(new Taken(line.split(" ", 3)[2], 0, Integer.parseInt(pickedOf[1]), Integer.parseInt(pickedOf[0])));
                }
                default -> throw new IllegalArgumentException("a run can't hold this line, or a later version wrote it: " + line);
            }
        }
        Places places = loud == null ? Places.ALL_LOUD : Places.ofWords(loud, early, interns);
        return new Recording(List.copyOf(taken), places, stores.isEmpty() ? Promises.NONE : Promises.of(stores), open);
    }

    private static long hex(String s) {
        return Long.parseUnsignedLong(s, 16);
    }

    private static String word(Object v) {
        return switch (v) {
            case null -> "null";
            case Integer i -> "I" + i;
            case Long l -> "J" + l;
            case Float f -> "F" + Float.floatToRawIntBits(f);
            case Double d -> "D" + Double.doubleToRawLongBits(d);
            case Promises.Named n -> "N" + Long.toHexString(n.id());
            default -> throw new IllegalStateException("no way to write down a value of " + v.getClass());
        };
    }

    private static Object value(String w) {
        String v = w.substring(1);
        return switch (w.charAt(0)) {
            case 'n' -> null;
            case 'I' -> Integer.valueOf(v);
            case 'J' -> Long.valueOf(v);
            case 'F' -> Float.intBitsToFloat(Integer.parseInt(v));
            case 'D' -> Double.longBitsToDouble(Long.parseLong(v));
            case 'N' -> new Promises.Named(hex(v));
            default -> throw new IllegalArgumentException("no value: " + w);
        };
    }
}
