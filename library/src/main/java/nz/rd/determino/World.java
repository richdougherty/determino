package nz.rd.determino;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import nz.rd.determino.interp.vm.Look;
import nz.rd.determino.interp.vm.Machine;

/**
 * All there is between two steps, to be read. Of the heap it shows the memory: a thread may still hold stores of its own
 * that aren't there yet. One that a {@link Moment} gives stays as it is; one given to a rule is for that call only.
 */
public final class World {
    private final Machine vm;

    World(Machine vm) {
        this.vm = vm;
    }

    public List<Look.Thread> threads() {
        return Look.threads(vm);
    }

    /** Which thread waits for a lock that another holds, or for another's end. */
    /** The exceptions that ended threads. */
    public List<Look.Thrown> thrown() {
        return Look.thrown(vm);
    }

    public List<Look.Wait> waits() {
        return Look.waits(vm);
    }

    /**
     * What a static field holds, or what its object does, by a path: {@code "till"}, {@code "till.balance"}, {@code "queue.items[2].name"},
     * {@code "queue.items.length"}. A number, a character, a boolean, a String, null, an array as a list, or the name of an object
     * ({@code "Till@1000"}). Null as well where the path comes to a null on its way, or the class isn't loaded yet.
     */
    public Object field(Class<?> of, String path) {
        return Look.field(vm, of.getName(), path);
    }

    /**
     * The local variables of the method that a thread is in, or was in when it called the JDK, by their names. One whose value is
     * still on its way from memory is {@code "(not known yet)"}.
     */
    public Map<String, Object> locals(String thread) {
        List<Look.Thread> all = threads().stream().filter(t -> t.name().equals(thread)).toList();
        if (all.isEmpty()) {
            throw new IllegalArgumentException("no thread " + thread + " here, only " + threads().stream().map(Look.Thread::name).toList());
        }
        return Look.locals(vm, all.get(all.size() - 1).id());
    }

    /** The name of the thread that holds the lock of the object at this path (see {@link #field}), or null. */
    public String holder(Class<?> of, String path) {
        return Look.owner(vm, of.getName(), path);
    }

    /** A path as {@link #fields} writes it, {@code "Till.queue.items[2]"}, taken apart: the class's full name and the path in it. */
    String[] place(String words) {
        String[] best = null;
        for (String c : Look.classes(vm)) {
            for (String name : new String[] {c, c.substring(c.lastIndexOf('.') + 1)}) {
                if (words.startsWith(name + ".") && own(c)) {
                    if (best != null && !best[0].equals(c)) {
                        throw new IllegalArgumentException(words + " may be of " + best[0] + " or " + c + ": write the whole name");
                    }
                    best = new String[] {c, words.substring(name.length() + 1)};
                }
            }
        }
        if (best == null) {
            throw new IllegalArgumentException(words + ": no class of the program's loaded here has this name");
        }
        return best;
    }

    private static boolean own(String className) {
        return !new Look.At(className, "", null, -1).ofTheJdk() && !className.startsWith("nz.rd.determino.guest.");
    }

    Object field(String className, String path) {
        return Look.field(vm, className, path);
    }

    /** The static fields of the program's own classes that aren't final, as {@code "Till.balance"}, with what they hold. */
    public Map<String, Object> fields() {
        Map<String, Object> all = new TreeMap<>();
        for (String c : Look.classes(vm)) {
            if (own(c)) {
                Look.fields(vm, c).forEach((name, value) -> all.put(c.substring(c.lastIndexOf('.') + 1) + "." + name, value));
            }
        }
        return all;
    }
}
