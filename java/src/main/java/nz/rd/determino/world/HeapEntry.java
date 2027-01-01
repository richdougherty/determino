package nz.rd.determino.world;

import java.util.List;
import java.util.Locale;

/**
 * What is at an address of the emulated heap, as the library describes it.
 *
 * @param length the number of elements of an array
 * @param values the text of a String or the name of a Class; for each field of an object its name, kind and value; for
 *     each element of an array that was asked for its kind and value. {@link AbstractProcess#value} reads a kind and a value.
 */
record HeapEntry(Kind kind, String className, int length, List<String> values) {
    enum Kind { TEXT, CLASS, ARRAY, OBJECT }

    static HeapEntry parse(List<String> words) {
        Kind kind = Kind.valueOf(words.get(0).toUpperCase(Locale.ROOT));
        boolean isArray = kind == Kind.ARRAY;
        int length = isArray ? Integer.parseInt(words.get(2)) : 0;
        return new HeapEntry(kind, words.get(1), length, words.subList(isArray ? 3 : 2, words.size()));
    }
}
