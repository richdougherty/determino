# Software that runs

<!-- Written by scripts/what_works.py from software.toml. -->

**141** libraries and applications work, in the versions listed here. Most run a small everyday program, printing the same output as on a real JVM. For **45** (in bold), tests also steer the library into a rare moment.

A small program tells you little about a library as a whole, and no library's own test suite has been run in full yet. See [What works, and what is still to do](features.md) for the rest.

The programs are in [tests/libraries](../tests/libraries/libraries.txt). `scripts/library_programs.py NAME` downloads what one of them needs, runs it on a real JVM and in determino, and compares the output. The nightly workflow runs all of them on JDK 21 and 25 and on Semeru 21 and 25, whose JVM is OpenJ9. On JDK 21 each program also runs twice in determino, which must print the same after the same number of steps.

| | |
|---|---|
| Asynchronous and reactive | Apache Camel 4.8.2 and 4.24.0, **Cats Effect** 3.7.1, Clojure core.async 1.7.701, **JBoss Threads** 3.12.0, Kotlin coroutines 1.9.0, Mutiny 2.7.0, **Pekko** 1.1.2 and 2.0.0, Reactor 3.9.1, **RxJava** 3.1.10 and 3.1.12, **Vert.x** 4.5.11, 5.2.3 and 5.2.5, ZIO 2.1.14 |
| Concurrency and caches | **Agrona** 2.7.1, **Caffeine** 3.1.8 and 3.2.3, Ehcache 3.10.8, **Guava** 33.7.2 and 33.8.0, Infinispan 16.3.3, **JCTools** 4.0.7, **LMAX Disruptor** 4.0.0 |
| Connection pools | **c3p0** 0.15.1, Commons DBCP 2.13.0, **Commons Pool** 2.12.0 and 2.13.1, **HikariCP** 6.2.1 and 7.1.0, **HttpCore** 5.4.4 and 5.5.1 |
| Databases and data access | Derby 10.16.1.1, Eclipse Store 4.4.0, Flyway 11.1.0, **H2** 2.3.232 and 2.6.260, Hibernate ORM 6.6.4, HSQLDB 2.7.4, JDBI 3.56.0, jOOQ 3.19.16, **Lettuce** 7.9.0, LevelDB in Java (iq80) 0.12, Lucene 9.12.1, MapDB 3.1.0, MyBatis 3.5.17 |
| Transactions | **Atomikos** 6.0.1, **Narayana** 7.3.4 |
| Messaging and clusters | ActiveMQ Artemis 2.58.0, ActiveMQ 6.1.4, Aeron 1.46.7, Curator 5.7.1 and 5.9.0, **Hazelcast** 5.7.0, JeroMQ 0.6.0, JGroups 5.5.9, **Kafka** 4.4.0, **Spring Kafka** 4.2.1, **Spring Messaging** 7.1.1, **ZooKeeper** 3.9.7 |
| Network and RPC | **Apache HttpClient** 5.4.1 and 5.6.5, Apache SSHD 2.14.0, AsyncHttpClient 2.12.3, GreenMail 2.1.2, **gRPC** 1.69.0 and 1.86.0, Java-WebSocket 1.5.7, **Netty** 4.1.115 and 4.2.20, **OkHttp** 4.12.0 and 5.5.1, Reactor Netty 1.3.0, Retrofit 2.11.0, RSocket 1.1.4, Thrift 0.21.0 |
| Web servers and frameworks | GraphQL Java 22.3, Helidon 4.1.5, Javalin 6.4.0, Jersey 3.1.9, **Jetty** 12.0.16 and 12.1.16, Ktor 2.3.13, Spring Boot 3.4.1, **Spring Session** 4.2.0, Spring 6.2.1 and 7.0.10, Tomcat 10.1.34, **Undertow** 2.3.18 and 2.4.4, WireMock 3.10.0 |
| Resilience and scheduling | **Bucket4j** 8.23.0, db-scheduler 15.1.1, **Failsafe** 3.3.2, **Quartz** 2.5.0 and 2.5.2, **Resilience4j** 2.4.0 |
| Logging, metrics, tracing | Brave 6.3.1, **Dropwizard Metrics** 4.2.40, **Log4j** 2.24.3 and 2.26.1, **Logback** 1.5.12, 1.6.6 and 1.6.10, **Logstash encoder** 9.0, **Micrometer** 1.14.2, 1.17.2 and 1.18.1, **OpenTelemetry** 1.69.1, **Prometheus client** 1.10.0, **Zipkin reporter** 3.5.3 |
| Serialisation and formats | Apache POI 5.3.0, Avro 1.12.0, Fastjson2 2.0.53, Fury 0.9.0, Gson 2.11.0, Jackson XML 2.16.1, Jackson 2.16.1, JAXB 4.0.5, jsoup 1.18.3, Kryo 5.6.2, Moshi 1.15.2, PDFBox 3.0.3, Protobuf 3.25.5, Saxon 12.5, SnakeYAML 2.6, XStream 1.4.21 |
| Dependency injection and class making | Byte Buddy 1.14.18, Guice 7.0.0, Hibernate Validator 8.0.2, Janino 3.1.12, Javassist 3.30.2, Weld 5.1.3 |
| Other languages on the JVM | Clojure 1.12.0, Groovy 4.0.24, Jython 2.7.4, Kotlin, MVEL 2.5.2, Nashorn 15.7, Rhino 1.7.15, **Scala** 2.13.18, 2.13.19-M1 and 3.3.4 |
| Templates | FreeMarker 2.3.34, Thymeleaf 3.1.3, Velocity 2.4.1 |
| Utilities | Commons Collections 4.4, Commons Compress 1.27.1, **Commons IO** 2.18.0 and 2.22.0, **Commons Lang** 3.19.0 and 3.22.0, Eclipse Collections 11.1.0, ICU4J 76.1, JGit 7.1.0, Joda-Time 2.13.0, LZ4 1.8.0, picocli 4.7.6, Vavr 0.10.5 |
| Security and cryptography | Bouncy Castle 1.79, Nimbus JOSE + JWT 9.48 |
| Testing and build tools | Ant 1.10.15, AssertJ 3.26.3, Awaitility 4.2.2, Eclipse's Java compiler 3.40.0, JaCoCo 0.8.12, as an agent, JUnit 5.11.4, Mockito 5.18.0, [as an agent](reference/emulated/jvm.md#java-agents), TestNG 7.10.2 |

## Several machines

Small programs with several machines in one world, run once and compared by hand while 0.7.2 was made: ZooKeeper and Ratis with three servers, JGroups, Infinispan, Hazelcast and JmDNS with two. Hazelcast's nodes found each other and counted right; its shutdown was not waited for. On one machine, in the same way: Artemis and MapDB.
