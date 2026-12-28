import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.*;

public class Broker {
    public static void main(String[] a) throws Throwable {
        Path dir = Files.createDirectories(Path.of(a.length > 0 ? a[0] : "/data"));
        Path conf = dir.resolve("server.properties");
        String log = dir.resolve("log").toString();
        Files.writeString(conf, String.join("\n", "process.roles=broker,controller", "node.id=1",
            "controller.quorum.voters=1@127.0.0.1:9093", "listeners=PLAINTEXT://127.0.0.1:9092,CONTROLLER://127.0.0.1:9093",
            "controller.listener.names=CONTROLLER", "advertised.listeners=PLAINTEXT://127.0.0.1:9092", "log.dirs=" + log,
            "offsets.topic.replication.factor=1", "offsets.topic.num.partitions=1", "transaction.state.log.replication.factor=1",
            "transaction.state.log.min.isr=1", "group.initial.rebalance.delay.ms=0", "num.network.threads=1", "num.io.threads=1",
            "log.cleaner.enable=false", "background.threads=1", ""));
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", a.length > 1 ? a[1] : "warn");
        int status = kafka.tools.StorageTool.execute(new String[] {"format", "-t", "AAAAAAAAAAAAAAAAAAAAAQ", "-c", conf.toString()}, System.out);
        System.out.println("formatted " + status);
        Thread broker = new Thread(() -> kafka.Kafka.main(new String[] {conf.toString()}));
        broker.setDaemon(true);
        broker.start();
        Map<String, Object> p = new HashMap<>(Map.of("bootstrap.servers", "127.0.0.1:9092"));
        try (Admin admin = Admin.create(p)) {
            admin.createTopics(List.of(new NewTopic("t", 1, (short) 1))).all().get();
        }
        System.out.println("topic made");
        try (Producer<String, String> out = new KafkaProducer<>(p, new StringSerializer(), new StringSerializer())) {
            for (int i = 0; i < 3; i++) System.out.println("sent to " + out.send(new ProducerRecord<>("t", "k" + i, "v" + i)).get().offset());
        }
        p.put("group.id", "g");
        p.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> in = new KafkaConsumer<>(p, new StringDeserializer(), new StringDeserializer())) {
            in.subscribe(List.of("t"));
            for (int n = 0; n < 3; ) {
                for (ConsumerRecord<String, String> r : in.poll(Duration.ofSeconds(1))) {
                    System.out.println(r.offset() + " " + r.key() + "=" + r.value());
                    n++;
                }
            }
            in.commitSync();
        }
        System.out.println("over");
        System.exit(0);
    }
}
