package nz.rd.determino;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import nz.rd.determino.interp.Ending;
import nz.rd.determino.interp.vm.Look;

/**
 * What went wrong in a run, in a sentence or two; or nothing, where that isn't sure. An experiment: it knows four stories.
 *
 * <p><b>A value was lost:</b> one thread wrote it, and another wrote over it before anybody had read it. That happens in many a program that is
 * right, so it is told only where it is what made the difference: the failing run and the nearest one that goes right part at an access of
 * one of these two threads to this place, where the other's comes first instead; the lost write is the first one after that; and in the
 * run that goes right that value isn't lost. Told only where threads take turns: on a processor a step doesn't say what it read.
 *
 * <p><b>A value changed between a look and what was done after it:</b> one thread read it, another wrote it, and the first went on to its next write.
 * Told as carefully: they part at an access of these two to this place, and in the run that goes right it doesn't happen between them.
 *
 * <p><b>A signal that was missed:</b> a thread waits for a notify, and every one there was came when nobody waited. Read off the run, on any platform.
 *
 * <p><b>A deadlock:</b> threads that can't go on, each waiting for what the next one holds, or for its end. Read off the last state, on any platform.
 */
final class Why {
    private static final Pattern ACCESS = Pattern.compile("(reads|writes) (.+?) = (.*?)(?:, and writes nothing: .*)?", Pattern.DOTALL);
    /** These read what they write over. */
    private static final Pattern ATOMIC = Pattern.compile("(?i).*(compareAnd|getAnd|AndGet|AndSet|exchange|AndUpdate|AndAccumulate).*");

    private record Access(Step step, boolean writes, String place, String value) {}

    private final Run run;
    /** The nearest run that goes right, or null. */
    private final Beside beside;

    private Why(Run run, Beside beside) {
        this.run = run;
        this.beside = beside;
    }

    /** The sentence, or null. */
    static String of(Run run, Beside beside) {
        Why why = new Why(run, beside);
        String told = run.ending() == Ending.STUCK ? why.deadlock() : null;
        told = told == null && run.ending() == Ending.STUCK ? why.missed() : told;
        told = told == null && beside != null ? why.lost() : told;
        return told == null && beside != null ? why.changed() : told;
    }

    private String deadlock() {
        World end = run.at(run.steps()).world();
        Map<Integer, Look.Thread> threads = end.threads().stream().collect(Collectors.toMap(Look.Thread::id, t -> t));
        Map<Integer, Look.Wait> waits = end.waits().stream().collect(Collectors.toMap(Look.Wait::thread, w -> w));
        for (Look.Wait first : waits.values()) {
            List<Look.Wait> round = new ArrayList<>();
            for (Look.Wait w = first; w != null && !round.contains(w); w = waits.get(w.holder())) {
                round.add(w);
            }
            if (round.get(round.size() - 1).holder() != first.thread()) {
                continue; // it waits for a round, or for nobody who waits
            }
            StringBuilder b = new StringBuilder("A deadlock: " + (round.size() == 2 ? "two threads wait for each other." : round.size() + " threads wait in a round."));
            for (Look.Wait w : round) {
                Look.Thread t = threads.get(w.thread());
                String holder = threads.get(w.holder()).name();
                b.append("\n  ").append(t.name()).append(" waits ").append(t.where() == null ? "" : "at " + line(t.where()) + " ").append("for ").append(w.what());
                if (!w.what().startsWith("the end of ")) {
                    List<Step> used = run.path().stream().filter(s -> s.who().equals(holder) && (s.what().equals("takes " + w.what()) || s.what().equals("uses " + w.what()))).toList();
                    b.append(", which ").append(holder).append(used.size() == 1 && used.get(0).where() != null ? " took at " + line(used.get(0).where()) : " has");
                }
            }
            return b.toString();
        }
        return null;
    }

    private static final Pattern NOTIFY = Pattern.compile("notifies on (\\S+@\\w+)(, where nobody waits)?");

    /** Somebody waits for a notify, and all there were came when nobody waited. */
    private String missed() {
        List<Step> path = run.path();
        for (Look.Thread t : run.at(run.steps()).world().threads()) {
            if (t.waitsFor() == null || !t.waitsFor().startsWith("a notify on ")) {
                continue;
            }
            String id = t.waitsFor().replaceFirst(".*@", "@"), of = null;
            Step early = null;
            boolean all = true;
            for (Step s : path) {
                Matcher m = NOTIFY.matcher(s.what());
                if (m.matches() && m.group(1).endsWith(id)) {
                    early = s;
                    of = m.group(1);
                    all &= m.group(2) != null;
                }
            }
            if (early != null && all && !early.who().equals(t.name())) {
                return "A signal was missed. " + early.who() + " notified on " + of + at(early) + " when nobody waited there; " + t.name() + " waits for it now"
                        + (t.where() == null ? "" : " (" + line(t.where()) + ")") + ", and nobody is left who would notify again.";
            }
        }
        return null;
    }

    private String changed() {
        List<Step> path = run.path(), right = beside.other().path();
        Access here = access(path.get(beside.step())), there = access(right.get(beside.step()));
        if (here == null || there == null || !here.place.equals(there.place) || !(here.writes || there.writes) || here.step.who().equals(there.step.who())) {
            return null;
        }
        for (String who : List.of(here.step.who(), there.step.who())) {
            String other = who.equals(here.step.who()) ? there.step.who() : here.step.who();
            Access[] c = changed(path, beside.step(), here.place, who, other);
            if (c != null && changed(right, 0, here.place, who, other) == null) {
                String name = named(here.place), act = c[3].place.equals(here.place) ? " there" : " to " + named(c[3].place);
                return "A value changed between a look and what was done after it. " + who + " read " + c[0].value + " from " + name + at(c[0].step) + "; then " + other + " wrote " + c[1].value + " there"
                        + at(c[1].step) + "; and " + who + (c[2] == null ? ", without looking again," : " read " + c[2].value + at(c[2].step) + " and") + " wrote " + c[3].value + act + at(c[3].step) + "."
                        + "\nIn the nearest run that goes right, " + there.step.who() + " " + there.step.what().split(" ")[0] + " " + name + " before " + here.step.who() + " " + here.step.what().split(" ")[0] + " it.";
            }
        }
        return null;
    }

    /**
     * {@code who}'s last look at the place before {@code other} wrote something else there at {@code from} or later, that write, who's next look if there was one, and who's next
     * write to anywhere; or null. A next look from the same line is a loop that waits for the change: null as well.
     */
    private Access[] changed(List<Step> path, int from, String place, String who, String other) {
        Access look = null, write = null, again = null;
        for (int i = 0; i < path.size(); i++) {
            Step s = path.get(i);
            Access a = access(s);
            if (a == null) {
                if (s.what().contains(place) || s.who().equals(who) && s.what().equals("goes on")) {
                    return null; // it doesn't say what it did
                }
            } else if (s.who().equals(who)) {
                if (a.writes && write != null) {
                    return atomic(s) ? null : new Access[] {look, write, again, a};
                }
                if (a.place.equals(place)) {
                    if (write == null) {
                        look = a.writes ? null : a;
                    } else if (String.valueOf(s.where()).equals(String.valueOf(look.step.where()))) {
                        return null;
                    } else {
                        again = a;
                    }
                }
            } else if (a.writes && a.place.equals(place)) {
                if (!s.who().equals(other) || write != null) {
                    return null;
                }
                write = look != null && i >= from && !a.value.equals(look.value) ? a : null;
                look = write == null ? null : look;
            }
        }
        return null;
    }

    private static Access access(Step s) {
        Matcher m = ACCESS.matcher(s.what());
        return m.matches() ? new Access(s, m.group(1).equals("writes"), m.group(2), m.group(3)) : null;
    }

    private static boolean atomic(Step s) {
        return s.stack().stream().takeWhile(Look.At::ofTheJdk).anyMatch(at -> ATOMIC.matcher(at.method()).matches());
    }

    private String lost() {
        List<Step> path = run.path(), right = beside.other().path();
        Access here = access(path.get(beside.step())), there = access(right.get(beside.step()));
        if (here == null || there == null || !here.place.equals(there.place) || !(here.writes || there.writes)) {
            return null;
        }
        String place = here.place;
        Set<String> two = Set.of(here.step.who(), there.step.who());
        int[] pair = lostFrom(path, beside.step(), place);
        if (pair == null) {
            return null;
        }
        Access lost = access(path.get(pair[0])), over = access(path.get(pair[1]));
        if (!two.equals(Set.of(lost.step.who(), over.step.who())) || isLost(right, lost)) {
            return null;
        }
        Access looked = null;
        for (Step s : path.subList(0, pair[0])) {
            Access a = access(s);
            looked = a != null && a.place.equals(place) && s.who().equals(over.step.who()) ? a : looked;
        }
        String name = named(place);
        return "A value was lost. " + lost.step.who() + " wrote " + lost.value + " to " + name + at(lost.step) + ", and " + over.step.who() + " wrote " + over.value + " over it" + at(over.step)
                + " before anybody had read it."
                + (looked == null || looked.writes ? "" : "\n" + over.step.who() + " had last looked there when it held " + looked.value + at(looked.step) + ".")
                + "\nIn the nearest run that goes right, " + there.step.who() + " " + there.step.what().split(" ")[0] + " there before " + here.step.who() + " " + here.step.what().split(" ")[0] + " there.";
    }

    /** From {@code from} on, the first write to this place and the next access to it, if that is another thread's write of something else that didn't read what was there. Else null. */
    private static int[] lostFrom(List<Step> path, int from, String place) {
        int first = -1;
        for (int i = from; i < path.size(); i++) {
            Step s = path.get(i);
            Access a = access(s);
            if (a == null ? s.what().contains(place) || (first >= 0 && s.what().equals("goes on")) : !a.place.equals(place) && s.what().contains(place)) {
                return null; // a step that does more than one thing, or doesn't say what
            }
            if (a == null || !a.place.equals(place)) {
                continue;
            }
            if (first < 0) {
                first = a.writes ? i : -1;
            } else {
                Access w = access(path.get(first));
                return a.writes && !atomic(s) && !s.who().equals(w.step.who()) && !a.value.equals(w.value) ? new int[] {first, i} : null;
            }
        }
        return null;
    }

    /** Whether what {@code lost} wrote is written over unread in this run too. */
    private static boolean isLost(List<Step> path, Access lost) {
        for (int i = 0; i < path.size(); i++) {
            Access a = access(path.get(i));
            if (a != null && a.writes && a.place.equals(lost.place) && a.value.equals(lost.value) && a.step.who().equals(lost.step.who()) && lostFrom(path, i, lost.place) != null) {
                return true;
            }
        }
        return false;
    }

    /** The line of the program's own code. */
    private String at(Step s) {
        if (s.where() == null) {
            return "";
        }
        Look.At own = run.calledFrom(s.stack(), s.where());
        return " (" + line(own == null ? s.where() : own) + ")";
    }

    private static String line(Look.At at) {
        return at.toString().replaceFirst(".*\\((.*)\\)", "$1");
    }

    /** A place as the program has it: a field without its object's number, where there is only one such object in the run; an element by a field that holds the array. */
    private String named(String place) {
        Matcher element = Pattern.compile("(.+\\[\\]@\\w+)\\[(\\d+)\\]").matcher(place);
        if (element.matches()) {
            return run.at(beside.step()).snapshot().lines().stream().filter(l -> l.endsWith(" = " + element.group(1)) && !l.contains(": ")).findFirst()
                    .map(l -> l.substring(0, l.length() - element.group(1).length() - 3).replaceFirst("@\\w+", "") + "[" + element.group(2) + "]").orElse(place);
        }
        String of = place.replaceFirst("@\\w+.*", "");
        Set<String> all = run.path().stream().map(Why::access).filter(a -> a != null && a.place.startsWith(of + "@")).map(a -> a.place.replaceFirst("(@\\w+).*", "$1")).collect(Collectors.toSet());
        return all.size() > 1 ? place : place.replaceFirst("@\\w+", "");
    }
}
