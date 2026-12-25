package nz.rd.determino;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import nz.rd.determino.interp.sched.Chooser;
import nz.rd.determino.interp.sched.Offer;
import nz.rd.determino.interp.sched.Sleep;
import nz.rd.determino.interp.sched.Steered;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/**
 * What must happen, by words, one after another. A thread goes: {@code "Ann to Till.java:8"} (until she stands before a step at that
 * line), {@code "Ann to checked"} (she has passed {@code Determino.mark("checked")}), {@code "Bob to Till.pay"} (he is in that method, or waits in it),
 * {@code "Ann to the write of Till.balance"} (or the read; she stands before it; of any object of the class, or of {@code Till@1000001b} alone), {@code "Bob to end"}, {@code "Ann 2"} (two steps). A thread that isn't there yet is waited for, while the others go on; and if she can't go on, others first finish the call into the JDK that they are in.
 *
 * <p>The world moves: {@code "time passes"} (the first timed wait runs out, though threads could still go on), {@code "the power fails"}, {@code "the collector collects"}, {@code "Ann wakes for no reason"} (she goes until she waits, and wakes),
 * {@code "the clock is set forward"} (or back), {@code "the disk is full"}, {@code "the disk will refuse the next write-out"}. Each only in a world where it may: {@link Setup#with}.
 *
 * <p>Or nothing is said until something is seen: {@code "when Ann passes checked"} (a mark), {@code "when it has printed ready"}.
 *
 * <p>Before that, and after the last, whoever else chooses does: a search, or, in a single run, each goes on as long as it can. What can't be followed stops the run and says why.
 */
final class Script implements Steered.Driver, Machine.Watch {
    private static final Pattern WORDS = Pattern.compile("(.+?) (?:to (.+)|(\\d+))"),
            WORLD = Pattern.compile("time passes|the (?:power|collector|clock|disk) .*\\D|the processor of .+ (?:finishes|shows) .+"),
            WAKES = Pattern.compile("(.+) wakes for no reason"), MARK = Pattern.compile("when (.+) passes (.+)"), PRINTED = Pattern.compile("when it has printed \"?(.+?)\"?");

    /** {@code to}: "end", a line, an access, a method or a mark, or null; then {@code steps} counts. {@code world}: what happens instead. {@code when}: nothing is said until then. */
    private record Part(String words, String who, String to, int steps, String world, Matcher when) {
        static Part of(String said) {
            String words = said.trim();
            for (Pattern p : new Pattern[] {MARK, PRINTED}) {
                Matcher m = p.matcher(words);
                if (m.matches()) {
                    return new Part(words, null, null, 0, null, m);
                }
            }
            Matcher wakes = WAKES.matcher(words);
            if (wakes.matches()) {
                return new Part(words, wakes.group(1), null, 0, "the JVM lets " + wakes.group(1) + " go on from its wait for no reason", null);
            }
            if (WORLD.matcher(words).matches()) {
                return new Part(words, null, null, 0, words.equals("time passes") ? "the clock ends the timed wait" : words, null);
            }
            Matcher m = WORDS.matcher(words);
            if (!m.matches() || words.startsWith("when ")) {
                throw new IllegalArgumentException("\"" + words + "\" is no part of a script: say \"Ann to Till.java:8\", \"Ann to end\", \"Ann 2\", \"time passes\", \"when Ann passes checked\" or \"when it has printed ready\"");
            }
            return new Part(words, m.group(1), m.group(2), m.group(3) == null ? 0 : Integer.parseInt(m.group(3)), null, null);
        }
    }

    private final List<Part> parts = new ArrayList<>();
    private int now;
    private int done;
    /** How many marks the thread had passed when this part began: only one passed since then counts. */
    private Integer begun;
    private final TreeSet<String> passed = new TreeSet<>();
    private List<Look.Thread> threads = List.of();
    private List<Look.Option> could = List.of();
    private String printed = "";

    Script(String... words) {
        for (String w : words) {
            parts.add(Part.of(w));
        }
    }

    /** With somebody who chooses where nothing is said: whoever took a step goes on for as long as they can, then the first who can. */
    static Chooser alone(Script script) {
        return new Steered(script, new Chooser() {
            private long last = -1;

            @Override
            public int pick(List<Offer> offers) {
                int i = Math.max(0, offers.stream().map(Offer::doer).toList().indexOf(last));
                last = offers.get(i).doer();
                return i;
            }

            @Override
            public int choose(String kind, int n) {
                return 0;
            }
        });
    }

    @Override
    public void before(Machine vm, Supplier<List<Look.Option>> options) {
        if (now == parts.size()) {
            return;
        }
        threads = Look.threads(vm);
        printed = Look.printed(vm);
        could = options.get();
        if (could.isEmpty()) {
            ended();
        }
    }

    /** Whether a thread is on its way to where a part wants it: then each of its accesses is a step, so that it can be stopped at any. */
    boolean stopsEverywhere(int thread) {
        Part p = thread != Machine.EVERY && now < parts.size() ? parts.get(now) : null;
        return p != null && p.who != null && !"end".equals(p.to) && threads.stream().anyMatch(t -> t.id() == thread && t.name().equals(p.who));
    }

    private boolean ofMany;
    private String gaveUp;

    /** One run of a search: one that can't follow says nothing of the others, and is given up. */
    Script ofMany() {
        ofMany = true;
        return this;
    }

    /** Why the run was given up, or null. */
    String gaveUp() {
        return gaveUp;
    }

    @Override
    public boolean over() {
        return now == parts.size();
    }

    /** How many of its parts were followed. */
    int followed() {
        return now;
    }

    @Override
    public int pick(List<Offer> offers) {
        while (now < parts.size()) {
            Part p = parts.get(now);
            if (p.when != null) {
                if (!seen(p.when)) {
                    return -1;
                }
                next();
                continue;
            }
            if (p.world != null) {
                for (int k = 0; k < could.size(); k++) {
                    if ((could.get(k).who() + " " + could.get(k).what()).replaceFirst("@\\w+", p.world.contains("@") ? "$0" : "").startsWith(p.world)) {
                        next();
                        return k;
                    }
                }
                if (p.who != null && option(p.who) >= 0) {
                    return option(p.who); // she goes until she waits
                }
                return somebodyElse(offers, p, "nothing of the kind can happen here: is it one that the world was given by with(...)?");
            }
            Look.Thread t = threads.stream().filter(x -> x.name().equals(p.who)).findFirst().orElse(null);
            int i = option(p.who);
            if (p.to == null ? done == p.steps : p.to.equals("end") ? t != null && t.ended() : t != null && there(p.to, t, i < 0 ? null : could.get(i))) {
                next();
                continue;
            }
            if (begun == null) {
                begun = t == null ? 0 : t.passed().size();
            }
            if (i >= 0) {
                if (line(could.get(i)) != null) {
                    passed.add(line(could.get(i)));
                }
                done++;
                return i;
            }
            int busy = busyInTheJdk();
            if (t != null && !t.ended() && busy >= 0) {
                return busy; // as main is in Thread.start, with a lock that Ann needs to begin
            }
            if (t != null) {
                throw cant(p, t.ended() ? p.who + " has ended; it had steps at " + passed + (t.passed().isEmpty() ? "" : " and passed the marks " + t.passed())
                        : p.who + " can't go on" + (t.waitsFor() == null ? "" : " and waits for " + t.waitsFor()));
            }
            return somebodyElse(offers, p, p.who + " isn't there, and nobody can go on but those who were told to stop");
        }
        return -1;
    }

    private void next() {
        now++;
        begun = null;
        done = 0;
        passed.clear();
    }

    /** What a part waits for isn't there yet: a thread goes on that wasn't told where to stop. */
    private int somebodyElse(List<Offer> offers, Part p, String otherwise) {
        for (int k = 0; k < could.size(); k++) {
            String who = could.get(k).who();
            if (offers.get(k).mover() == Offer.Mover.THREAD && parts.subList(0, now).stream().noneMatch(earlier -> who.equals(earlier.who) || (earlier.when != null && earlier.when.pattern() == MARK && who.equals(earlier.when.group(1))))) {
                return k;
            }
        }
        throw cant(p, otherwise);
    }

    private boolean seen(Matcher when) {
        return when.pattern() == PRINTED ? printed.contains(when.group(1)) : threads.stream().anyMatch(t -> t.name().equals(when.group(1)) && t.passed().contains(when.group(2)));
    }

    private int option(String who) {
        for (int i = 0; i < could.size(); i++) {
            if (could.get(i).who().equals(who)) {
                return i;
            }
        }
        return -1;
    }

    private static final Pattern ACCESS = Pattern.compile("the (read|write) of (.+)");

    /** {@code next}: the step she stands before, or null if she can't go on. */
    private boolean there(String to, Look.Thread t, Look.Option next) {
        if (t.passed().subList(begun == null ? t.passed().size() : begun, t.passed().size()).contains(to)) {
            return true;
        }
        if (t.stack().stream().anyMatch(a -> to.equals(a.className().replaceFirst(".*\\.", "") + "." + a.method()))) {
            return true; // also if she waits in it
        }
        if (next == null) {
            return false;
        }
        Matcher access = ACCESS.matcher(to);
        if (access.matches()) {
            String place = Pattern.quote(access.group(2));
            return next.what().replaceFirst("@\\w+", access.group(2).contains("@") ? "$0" : "").matches((access.group(1).equals("read") ? "(reads|comes to a load of) " : "(writes|comes to a store to) ") + place + "( = .*)?");
        }
        return to.equals(line(next));
    }

    /** A thread that is in the middle of a call into the JDK and can go on. */
    private int busyInTheJdk() {
        for (int i = 0; i < could.size(); i++) {
            if (could.get(i).through() != null) {
                return i;
            }
        }
        return -1;
    }

    private static String line(Look.Option o) {
        return o.where() == null || o.where().line() < 0 ? null : o.where().file() + ":" + o.where().line();
    }

    /** The run is over. What waited for something to be seen may have waited in vain; the rest may not. */
    private void ended() {
        while (now < parts.size() && "end".equals(parts.get(now).to) && threads.stream().anyMatch(t -> t.name().equals(parts.get(now).who) && t.ended())) {
            now++;
        }
        if (now < parts.size() && parts.get(now).when == null) {
            Part p = parts.get(now);
            List<String> there = threads.stream().map(Look.Thread::name).toList();
            throw cant(p, p.who == null || there.contains(p.who) ? "the run is over" : "there was no thread " + p.who + " in the whole run, only " + String.join(", ", there));
        }
    }

    /** For a run that is over: all of it must have been followed, also what waited for something to be seen. */
    void followedToTheEnd() {
        ended();
        if (now < parts.size()) {
            throw cant(parts.get(now), "that never came");
        }
    }

    private RuntimeException cant(Part p, String why) {
        String message = "the script can't be followed at \"" + p.words + "\": " + why;
        if (ofMany) {
            gaveUp = message;
            return new Sleep.Redundant();
        }
        return new IllegalStateException(message);
    }
}
