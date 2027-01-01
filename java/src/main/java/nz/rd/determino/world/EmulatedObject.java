package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An object in the emulated heap, as currently stored in memory. A store still waiting in a thread is not included. */
public final class EmulatedObject {
    final EmulatedProcess process;
    private final long address;

    EmulatedObject(EmulatedProcess process, long address) {
        this.process = process;
        this.address = address;
    }

    public long address() {
        return address;
    }

    public String className() {
        return process.heapEntry(address).className();
    }

    /**
     * Fields by name, with superclass fields first. If two have the same name, that of the last class is kept. An array
     * has none.
     */
    public Map<String, Object> fields() {
        HeapEntry entry = process.heapEntry(address);
        Map<String, Object> all = new LinkedHashMap<>();
        if (entry.kind() == HeapEntry.Kind.OBJECT) {
            List<String> values = entry.values();
            for (int i = 0; i < values.size(); i += 3) {
                all.put(values.get(i), process.value(values.get(i + 1), values.get(i + 2)));
            }
        }
        return all;
    }

    /**
     * The value of a field: a Boolean, Character, Long for any whole number, Double, String, EmulatedObject, or null.
     */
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

    /** The number of elements of an array. */
    public int length() {
        HeapEntry entry = process.heapEntry(address);
        if (entry.kind() != HeapEntry.Kind.ARRAY) {
            throw new IllegalArgumentException(this + " is not an array");
        }
        return entry.length();
    }

    /** The elements of an array. */
    public List<Object> elements() {
        return elements(0, length());
    }

    /**
     * The elements of an array from {@code start} up to {@code end}. An array can have more of them than there is room for
     * here, if the program stored to few.
     */
    public List<Object> elements(int start, int end) {
        if (start < 0 || end < start || end > length()) {
            throw new IndexOutOfBoundsException("elements " + start + " to " + end + " of " + length());
        }
        HeapEntry entry = process.heapEntry(address, start, end);
        List<Object> all = new ArrayList<>();
        List<String> values = entry.values();
        for (int i = 0; i < values.size(); i += 2) {
            all.add(process.value(values.get(i), values.get(i + 1)));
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
