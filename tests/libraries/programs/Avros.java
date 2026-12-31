import java.io.*;
import java.util.*;
import org.apache.avro.*;
import org.apache.avro.file.*;
import org.apache.avro.generic.*;
import org.apache.avro.io.*;
import org.apache.avro.reflect.*;

/** Records by schema, a file of them read with a newer schema, and a class by reflection. */
public class Avros {
    public static class P { String name; int age; List<String> tags = new ArrayList<>(); public P() { } }
    public static void main(String[] a) throws Exception {
        Schema one = new Schema.Parser().parse("{\"type\":\"record\",\"name\":\"R\",\"fields\":[{\"name\":\"id\",\"type\":\"long\"},{\"name\":\"n\",\"type\":[\"null\",\"string\"]}]}");
        Schema two = new Schema.Parser().parse("{\"type\":\"record\",\"name\":\"R\",\"fields\":[{\"name\":\"id\",\"type\":\"long\"},{\"name\":\"more\",\"type\":\"int\",\"default\":7}]}");
        File f = File.createTempFile("avro", ".avro");
        try (var w = new DataFileWriter<GenericRecord>(new GenericDatumWriter<>(one))) {
            w.setCodec(CodecFactory.deflateCodec(6)).create(one, f);
            for (int i = 0; i < 100; i++) { GenericRecord r = new GenericData.Record(one); r.put("id", (long) i * i); r.put("n", i % 2 == 0 ? null : "n" + i); w.append(r); }
        }
        long sum = 0; String last = "";
        try (var r = new DataFileReader<GenericRecord>(f, new GenericDatumReader<>(null, two))) { for (GenericRecord x : r) { sum += (Long) x.get("id"); last = "" + x; } }
        System.out.println(sum + " " + last);
        P p = new P(); p.name = "ann"; p.age = 5; p.tags.add("x");
        ByteArrayOutputStream o = new ByteArrayOutputStream(); Encoder e = EncoderFactory.get().binaryEncoder(o, null);
        new ReflectDatumWriter<>(P.class).write(p, e); e.flush();
        P q = new ReflectDatumReader<>(P.class).read(null, DecoderFactory.get().binaryDecoder(o.toByteArray(), null));
        System.out.println(o.size() + " " + q.name + q.age + q.tags + " " + ReflectData.get().getSchema(P.class).getFields().size());
    }
}
