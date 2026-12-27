package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An object in the emulated heap, as memory has it now. A store that still waits in a thread isn't in it. */
public final class EmulatedObject {
    private final EmulatedProcess process;
    private final long address;

    EmulatedObject(EmulatedProcess process, long address) {
        this.process = process;
        this.address = address;
    }

    private List<String> words() {
        return process.thing(address);
    }

    public long address() {
        return address;
    }

    public String className() {
        return words().get(1);
    }

    /** By name, those of the classes above first. Of two with one name, the last class's. Of an array: none. */
    public Map<String, Object> fields() {
        List<String> words = words();
        Map<String, Object> all = new LinkedHashMap<>();
        for (int i = 2; words.get(0).equals("object") && i < words.size(); i += 3) {
            all.put(words.get(i), process.value(words.get(i + 1), words.get(i + 2)));
        }
        return all;
    }

    /** A field: a Boolean, a Character, a Long for each whole number, a Double, a String, an EmulatedObject or null. */
    public Object get(String field) {
        Map<String, Object> all = fields();
        if (!all.containsKey(field)) {
            throw new IllegalArgumentException(className() + " has no field " + field);
        }
        return all.get(field);
    }

    /** A field that refers to an object. */
    public EmulatedObject object(String field) {
        return (EmulatedObject) get(field);
    }

    /** What is in an array. */
    public List<Object> elements() {
        List<String> words = words();
        if (!words.get(0).equals("array")) {
            throw new IllegalArgumentException(this + " is no array");
        }
        List<Object> all = new ArrayList<>();
        for (int i = 2; i < words.size(); i += 2) {
            all.add(process.value(words.get(i), words.get(i + 1)));
        }
        return Collections.unmodifiableList(all);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EmulatedObject o && o.address == address && o.process.equals(process);
    }

    @Override
    public int hashCode() {
        return Long.hashCode(address);
    }

    @Override
    public String toString() {
        return className() + "@" + address;
    }
}
