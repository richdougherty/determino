import org.iq80.leveldb.*; import org.iq80.leveldb.impl.Iq80DBFactory; import java.io.File; import static org.iq80.leveldb.impl.Iq80DBFactory.*;
public class LevelDbs {
    public static void main(String[] a) throws Exception {
        File f = new File("level"); Options o = new Options().createIfMissing(true).compressionType(CompressionType.NONE).writeBufferSize(4096); try (DB d = Iq80DBFactory.factory.open(f, o)) { for (int i = 0; i < 300; i++) d.put(bytes(String.format("k%03d", i * 7 % 300)), bytes("value " + i)); try (WriteBatch b = d.createWriteBatch()) { b.delete(bytes("k001")); b.put(bytes("k002"), bytes("two")); d.write(b); } System.out.println(d.get(bytes("k001")) + " " + asString(d.get(bytes("k002")))); }
        try (DB d = Iq80DBFactory.factory.open(f, o); DBIterator i = d.iterator()) { int n = 0; for (i.seek(bytes("k100")); i.hasNext(); i.next()) n++; System.out.println(n + " " + asString(d.get(bytes("k299")))); } Iq80DBFactory.factory.destroy(f, o); System.out.println(f.exists());
    }
}
