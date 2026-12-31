import org.mapdb.*; import java.io.File; import java.util.concurrent.*;
public class MapDbs {
    public static void main(String[] a) throws Exception {
        File f = new File("t.db"); f.delete();
        try (DB d = DBMaker.fileDB(f).fileMmapEnable().transactionEnable().make()) { ConcurrentMap<String, Long> m = d.hashMap("m", Serializer.STRING, Serializer.LONG).createOrOpen(); for (long i = 0; i < 100; i++) m.put("k" + i, i); d.commit(); m.put("lost", 1L); d.rollback(); System.out.println(m.size() + " " + m.get("k7") + " " + m.get("lost")); }
        try (DB d = DBMaker.fileDB(f).transactionEnable().make()) { System.out.println(d.hashMap("m", Serializer.STRING, Serializer.LONG).open().size()); BTreeMap<Integer, String> t = d.treeMap("t", Serializer.INTEGER, Serializer.STRING).create(); for (int i = 0; i < 200; i++) t.put(i * 7 % 200, "v" + i); System.out.println(t.firstKey() + " " + t.subMap(10, 14)); d.commit(); } System.out.println(f.delete());
    }
}
