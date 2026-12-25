package probe.cov;

import java.util.*;
import java.util.stream.*;

/** Collections, sorting, streams, Optional, Random with a seed, UUID, java.time arithmetic. */
public class Coll {
    public static Object run() {
        StringBuilder b = new StringBuilder();
        List<Integer> l = new ArrayList<>(List.of(5, 3, 9, 1, 7)); Collections.sort(l); l.add(2, 42); l.remove(Integer.valueOf(9)); b.append(l).append(l.indexOf(42)).append(l.subList(1, 3)).append(' ');
        Map<String, Integer> hm = new HashMap<>(); for (String s : "the quick brown fox jumps over the lazy dog the end".split(" ")) hm.merge(s, 1, Integer::sum);
        b.append(new TreeMap<>(hm)).append(hm.get("the")).append(hm.containsKey("cat")).append(hm.getOrDefault("cat", -1)).append(' ');
        LinkedHashMap<Integer, String> lh = new LinkedHashMap<>(); for (int i = 5; i > 0; i--) lh.put(i, "v" + i); lh.remove(3); b.append(lh.keySet()).append(lh.values()).append(' ');
        TreeMap<Integer, String> tm = new TreeMap<>(Comparator.reverseOrder()); for (int i = 0; i < 20; i += 3) tm.put(i, "" + i); b.append(tm.firstKey()).append(tm.headMap(9)).append(tm.ceilingKey(10)).append(' ');
        ArrayDeque<Integer> dq = new ArrayDeque<>(); for (int i = 0; i < 20; i++) { dq.addFirst(i); dq.addLast(-i); } b.append(dq.pollFirst()).append(dq.pollLast()).append(dq.size()).append(' ');
        PriorityQueue<String> pq = new PriorityQueue<>(Comparator.comparing(String::length).thenComparing(Comparator.naturalOrder())); pq.addAll(List.of("ccc", "a", "bb", "aa", "dddd")); while (!pq.isEmpty()) b.append(pq.poll()).append(','); b.append(' ');
        int[] ia = {5, -1, 3, 99, 0, 7, 7, -20}; Arrays.sort(ia); long[] la = {3, 1, 2}; Arrays.sort(la); double[] da = {2.5, -1, Double.NaN, 0}; Arrays.sort(da); char[] ca = "hello".toCharArray(); Arrays.sort(ca); byte[] ba = {3, -3, 0}; Arrays.sort(ba); short[] sa = {9, 1}; Arrays.sort(sa); float[] fa = {1f, -0f, 0f}; Arrays.sort(fa);
        String[] strs = {"pear", "Apple", "fig"}; Arrays.sort(strs, String.CASE_INSENSITIVE_ORDER);
        b.append(Arrays.toString(ia)).append(Arrays.toString(la)).append(Arrays.toString(da)).append(new String(ca)).append(Arrays.toString(ba)).append(Arrays.toString(sa)).append(Arrays.toString(fa)).append(Arrays.toString(strs)).append(Arrays.binarySearch(ia, 7) >= 0).append(' ');
        int[] big = new int[500]; Random r = new Random(42); for (int i = 0; i < big.length; i++) big[i] = r.nextInt(1000); Arrays.sort(big); b.append(big[0]).append(',').append(big[250]).append(',').append(big[499]).append(' ').append(r.nextLong()).append(' ').append(r.nextDouble()).append(' ').append(r.nextGaussian()).append(' ');
        b.append(IntStream.rangeClosed(1, 10).filter(i -> i % 2 == 1).map(i -> i * i).sum()).append(' ');
        b.append(Stream.of("b", "a", "c", "a").distinct().sorted().collect(Collectors.joining("|", "<", ">"))).append(' ');
        Map<Character, Long> grouped = Stream.of("apple", "bob", "cat", "avocado").collect(Collectors.groupingBy((String s) -> s.charAt(0), TreeMap::new, Collectors.counting()));
        b.append(grouped).append(' ');
        b.append(Stream.iterate(1, x -> x * 2).limit(10).reduce(0, Integer::sum)).append(l.stream().mapToInt(Integer::intValue).max().getAsInt()).append(l.stream().anyMatch(x -> x > 40)).append(Stream.of(1, 2, 3).flatMap(x -> Stream.of(x, -x)).toList()).append(' ');
        b.append(Optional.ofNullable((String) null).map(String::length).orElse(-1)).append(Optional.of("x").filter(s -> s.isEmpty()).isPresent()).append(' ');
        StringJoiner sj = new StringJoiner(", ", "{", "}"); sj.add("a").add("b"); b.append(sj).append(' ');
        ListIterator<Integer> it = l.listIterator(); while (it.hasNext()) { int v = it.next(); if (v % 2 == 1) it.remove(); else it.set(v * 10); } b.append(l).append(' ');
        try { for (Integer x : l) l.add(x); } catch (ConcurrentModificationException e) { b.append("CME "); }
        try { List.of(1).add(2); } catch (UnsupportedOperationException e) { b.append("UOE "); }
        b.append(new UUID(42L, 7L)).append(UUID.fromString("9ccc8512-3e4e-37d5-b830-d8f6b92ad788").version()).append(' ');
        b.append(java.time.Duration.ofSeconds(3725).toString()).append(java.time.Instant.ofEpochMilli(86_400_000L * 365)).append(java.time.LocalDate.of(2024, 2, 28).plusDays(2)).append(java.time.LocalDate.of(2026, 12, 25).getDayOfWeek()).append(java.time.LocalDateTime.of(2020, 1, 1, 0, 0).minusSeconds(1)).append(' ');
        HashSet<String> hs = new HashSet<>(List.of("x", "y")); hs.retainAll(Set.of("y", "z")); b.append(hs).append(new TreeSet<>(Set.of(3, 1, 2)).descendingSet()).append(Collections.max(List.of(3, 8, 1))).append(Collections.nCopies(2, "z")).append(EnumSet.of(Thread.State.NEW, Thread.State.BLOCKED)).append(new BitSet() {{ set(3); set(70); }}).append(' ');
        b.append(Collections.unmodifiableList(l).size()).append(Arrays.asList(1, 2).contains(2)).append(new LinkedList<>(List.of(1, 2, 3)).removeLast()).append(Arrays.stream(new int[] {1, 2, 3}).boxed().collect(Collectors.toMap(x -> x, x -> x * x)));
        return b.toString();
    }
}
