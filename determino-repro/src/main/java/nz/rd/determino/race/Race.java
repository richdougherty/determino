package nz.rd.determino.race;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.run.Choice;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.run.Oracle;

/**
 * A race, written down: named roles, and the order in which a few of their steps happen. A prototype of one
 * description with several readers: the sandbox runs it as an oracle ({@link #oracle()}), a plain JVM runs it
 * under {@link RaceAgent}, and a person reads it.
 *
 * <pre>
 * race lost-update
 * A read  examples.RacyCounter.count
 * B read  examples.RacyCounter.count
 * A write examples.RacyCounter.count
 * B write examples.RacyCounter.count @ RacyCounter.lambda$main$0:10
 * </pre>
 *
 * An event is a role, a kind ({@code read}, {@code write} of a field; {@code call} of a method), the member, and
 * optionally where ({@code Class.method} or {@code Class.method:line}, simple class name). An event doesn't happen
 * before the one above it has; a role is whichever thread first reaches one of its events; everything the file
 * doesn't name runs freely.
 */
public record Race(String name, List<Event> events) {
    public enum Kind {
        READ,
        WRITE,
        CALL
    }

    /** @param owner binary class name; @param where null for anywhere */
    public record Event(String role, Kind kind, String owner, String member, String where) {
        String simpleOwner() {
            return owner.substring(owner.lastIndexOf('.') + 1);
        }

        /** Whether a step of the sandbox is this event's. */
        boolean matches(nz.rd.determino.internal.engine.Op op) {
            if (where != null
                    && (op.site() == null
                            || !(op.site().equals(where) || op.site().startsWith(where + ":")))) {
                return false;
            }
            return switch (kind) {
                case READ -> op.what().equals("read") && isField(String.valueOf(op.target()));
                case WRITE -> (op.what().equals("write") || op.what().equals("store")) && isField(String.valueOf(op.target()));
                case CALL -> op.what().equals(simpleOwner() + "." + member);
            };
        }

        /**
         * Whether {@code target} is this event's field: of its class, if static ({@code RacyCounter.count}); of any
         * object, if not ({@code Counter@t.0#1.count}), which goes by its own class, perhaps a subclass of the owner.
         */
        private boolean isField(String target) {
            return target.equals(simpleOwner() + "." + member) || target.contains("@") && target.endsWith("." + member);
        }

        @Override
        public String toString() {
            return role + " " + kind.name().toLowerCase() + " " + owner + "." + member
                    + (where == null ? "" : " @ " + where);
        }
    }

    public static Race read(Path file) throws IOException {
        return parse(Files.readString(file));
    }

    /** The most events a race may have: {@link RaceAgent} passes the events an instruction can be as an int's bits. */
    public static final int MAX_EVENTS = Integer.SIZE;

    /** @throws IllegalArgumentException naming the line, for anything that isn't a race file */
    public static Race parse(String text) {
        String name = "race";
        List<Event> events = new ArrayList<>();
        String[] lines = text.split("\n");
        for (int n = 1; n <= lines.length; n++) {
            String line = lines[n - 1].replaceAll("#.*", "").trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] w = line.split("\\s+");
            if (w[0].equals("race")) {
                if (w.length != 2) {
                    throw bad(n, "a race line is 'race NAME'", line);
                }
                name = w[1];
                continue;
            }
            if (w.length != 3 && !(w.length == 5 && w[3].equals("@"))) {
                throw bad(n, "not an event (ROLE KIND Owner.member [@ Class.method[:line]])", line);
            }
            Kind kind;
            try {
                kind = Kind.valueOf(w[1].toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw bad(n, "the kind '" + w[1] + "' is none of read, write, call", line);
            }
            int dot = w[2].lastIndexOf('.');
            if (dot <= 0 || dot == w[2].length() - 1) {
                throw bad(n, "'" + w[2] + "' isn't Owner.member (a binary class name, a dot, a field or method)", line);
            }
            String where = w.length == 5 ? w[4] : null;
            if (where != null && where.indexOf('.') <= 0) {
                throw bad(n, "'" + where + "' isn't Class.method or Class.method:line (simple class name)", line);
            }
            if (events.size() == MAX_EVENTS) {
                throw bad(n, "a race has at most " + MAX_EVENTS + " events", line);
            }
            events.add(new Event(w[0], kind, w[2].substring(0, dot), w[2].substring(dot + 1), where));
        }
        if (events.isEmpty()) {
            throw new IllegalArgumentException("no events: a race with nothing to order would count as run");
        }
        return new Race(name, List.copyOf(events));
    }

    private static IllegalArgumentException bad(int line, String why, String text) {
        return new IllegalArgumentException("line " + line + ": " + why + ": " + text);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("race " + name);
        for (Event e : events) {
            sb.append('\n').append(e);
        }
        return sb.toString();
    }

    /** Which event a thread may take next, and which thread is which role. The same rules in the sandbox and under the agent. */
    static final class Progress {
        final List<Event> events;
        final Map<Object, String> roles = new HashMap<>();
        int done;

        Progress(List<Event> events) {
            this.events = events;
        }

        /** The role of {@code thread}; one is given to it if {@code atEventOf} says it is at an event of a role nobody has yet. */
        String role(Object thread, java.util.function.Predicate<Event> atEventOf) {
            String role = roles.get(thread);
            if (role == null) {
                for (int i = done; i < events.size() && role == null; i++) {
                    Event e = events.get(i);
                    if (!roles.containsValue(e.role()) && atEventOf.test(e)) {
                        roles.put(thread, role = e.role());
                    }
                }
            }
            return role;
        }

        /** The index of {@code role}'s next event, or -1. */
        int next(String role) {
            for (int i = done; i < events.size(); i++) {
                if (events.get(i).role().equals(role)) {
                    return i;
                }
            }
            return -1;
        }
    }

    /**
     * The race in the sandbox: a thread about to take an event that isn't due yet is held (not chosen while anything
     * else can step); every other choice is the usual one. {@link Driver#finished} says whether every event happened.
     */
    public Driver oracle() {
        return new Driver();
    }

    public final class Driver implements Oracle, Engine.Listener {
        private final Progress p = new Progress(events);

        /** The event this thread's pending step is, or -1 if it is none of its role's next. */
        private int event(Choice.View v) {
            if (!v.isThread()) {
                return -1;
            }
            String role = p.role(v.id(), e -> e.matches(AgentView.of(v).op()));
            int next = role == null ? -1 : p.next(role);
            return next >= 0 && events.get(next).matches(AgentView.of(v).op()) ? next : -1;
        }

        @Override
        public int next(Choice.Next c) {
            for (int i = 0; i < c.size(); i++) {
                int e = event(c.enabled().get(i));
                if (e < 0 || e == p.done) {
                    return i;
                }
            }
            return 0; // Every thread is held: the race as written can't happen from here.
        }

        @Override
        public int resolve(Choice.Resolve c) {
            return 0;
        }

        @Override
        public void onStep(Choice.View agent) {
            if (event(agent) == p.done) {
                p.done++;
            }
        }

        public boolean finished() {
            return p.done == events.size();
        }

        public Map<Object, String> roles() {
            return Map.copyOf(p.roles);
        }
    }
}
