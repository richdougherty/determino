package nz.rd.determino.world;

import java.util.List;
import java.util.Locale;

/**
 * What is at an address of the emulated heap, as the library describes it.
 *
 * @param values the text of a String or the name of a Class; for each field of an object its name, kind and value; for
 *     each element of an array its kind and value. {@link AbstractProcess#value} reads a kind and a value.
 */
record HeapEntry(Kind kind, String className, List<String> values) {
    enum Kind { TEXT, CLASS, ARRAY, OBJECT }

    static HeapEntry parse(List<String> words) {
        return new HeapEntry(Kind.valueOf(words.get(0).toUpperCase(Locale.ROOT)), words.get(1), words.subList(2, words.size()));
    }
}
