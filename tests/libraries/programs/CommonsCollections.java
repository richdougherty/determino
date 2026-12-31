import org.apache.commons.collections4.*; import org.apache.commons.collections4.map.*; import org.apache.commons.collections4.bidimap.*; import java.util.*;
public class CommonsCollections {
    public static void main(String[] a) { LRUMap<Integer, String> l = new LRUMap<>(2); l.put(1, "a"); l.put(2, "b"); l.get(1); l.put(3, "c"); System.out.println(l.keySet() + " " + new TreeBidiMap<>(Map.of("k", 1)).getKey(1)); System.out.println(CollectionUtils.intersection(List.of(1, 2, 3), List.of(2, 3, 4)) + " " + ListUtils.partition(List.of(1, 2, 3, 4, 5), 2) + " " + new PatriciaTrieHere().at()); }
    static class PatriciaTrieHere { String at() { var t = new org.apache.commons.collections4.trie.PatriciaTrie<Integer>(); t.put("abc", 1); t.put("abd", 2); t.put("b", 3); return t.prefixMap("ab").toString(); } }
}
