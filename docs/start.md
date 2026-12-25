# Find your first race

In about ten minutes you will write a test for a class with a concurrency bug, watch it fail, make it fail again on purpose, and fix it. You don't need to know how to write concurrent tests, only JUnit.

## 1. Install determino

You need a JDK, 21 or 25, and Maven or Gradle, on Linux, macOS or Windows.

Open a project of your own that has JUnit 5 tests, or make an empty folder. Download `determino-0.4.9-maven-repository.zip` from the [releases page](https://github.com/richdougherty/determino/releases) and unzip it there:

```sh
unzip determino-0.4.9-maven-repository.zip -d determino-repository
```

In PowerShell on Windows:

```powershell
Expand-Archive determino-0.4.9-maven-repository.zip determino-repository
```

The folder is a small Maven repository, with _determino_ in it.

**With Maven**, this is a whole `pom.xml` for an empty folder. In a project of your own, add the repository, the `determino-junit` dependency and the `argLine`:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example</groupId>
  <artifactId>seats</artifactId>
  <version>1</version>

  <properties>
    <maven.compiler.release>21</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>

  <repositories>
    <repository>
      <id>determino</id>
      <url>file://${project.basedir}/determino-repository</url>
    </repository>
  </repositories>

  <dependencies>
    <dependency>
      <groupId>nz.rd.determino</groupId>
      <artifactId>determino-junit</artifactId>
      <version>0.4.9</version>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>org.junit.jupiter</groupId>
      <artifactId>junit-jupiter</artifactId>
      <version>5.11.4</version>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <artifactId>maven-surefire-plugin</artifactId>
        <version>3.5.2</version>
        <configuration>
          <argLine>-XX:+EnableDynamicAgentLoading -XX:-OmitStackTraceInFastThrow</argLine>
        </configuration>
      </plugin>
    </plugins>
  </build>
</project>
```

**With Gradle**, this is a whole `build.gradle.kts`. An empty folder also needs a `settings.gradle.kts`, which can be empty:

```kotlin
plugins {
    java
}

repositories {
    maven("determino-repository")
    mavenCentral()
}

dependencies {
    testImplementation("nz.rd.determino:determino-junit:0.4.9")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-XX:-OmitStackTraceInFastThrow")
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    // Hands the build's -Ddetermino.* settings on to the tests, which Gradle doesn't do by itself.
    systemProperties(providers.systemPropertiesPrefixedBy("determino.").get())
}
```

_determino_ is built and tested with JUnit 5.11.4.

The first flag saves you a warning when _determino_ starts. The second makes the JVM keep the message of every exception, which it otherwise drops for some that are thrown often.

To build _determino_ from its source instead, run `mvn -q install -DskipTests` in a copy of it. Then leave the `<repositories>` out of the `pom.xml`, or write `mavenLocal()` in place of `maven("determino-repository")`.

## 2. Write a test

A theatre sells each seat once. `book` returns true if you got the seat. Save this as `src/test/java/com/example/SeatsTest.java`:

<!-- doc:name example -->
```java
package com.example;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import nz.rd.determino.junit.DeterminoTest;

class SeatsTest {
    static class Seats {
        private final Map<String, String> sold = new ConcurrentHashMap<>();

        boolean book(String seat, String name) {
            if (sold.containsKey(seat)) {
                return false;
            }
            sold.put(seat, name);
            return true;
        }
    }

    @DeterminoTest
    void aSeatIsSoldOnce() throws InterruptedException {
        Seats seats = new Seats();
        AtomicInteger tickets = new AtomicInteger();
        Runnable customer = () -> {
            if (seats.book("12A", Thread.currentThread().getName())) {
                tickets.incrementAndGet();
            }
        };
        Thread ann = new Thread(customer, "ann");
        Thread bob = new Thread(customer, "bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        assertEquals(1, tickets.get());
    }
}
```

The test starts two customers who want the same seat, waits for both, and checks that one ticket was sold.

Can you see the bug? `ConcurrentHashMap` is safe to use from many threads, and that makes it easy to miss. If you change `@DeterminoTest` to JUnit's own `@Test`, the test passes nearly every time you run it.

## 3. Run it

With Maven:

```sh
mvn test -Dtest=SeatsTest
```

With Gradle, `gradle test --tests SeatsTest`. After a few seconds, most of them starting up, the test fails with this message:

<!-- doc:name example-output -->
```text
Ran the usual schedule, then random seeds 0 to 6, and found 1 failing outcome.
Options: X86_64 2026-12-typical

THREW: main: org.opentest4j.AssertionFailedError: expected: <1> but was: <2>
Replay it with:

    @DeterminoTest(replay = """
        determino schedule 1
        # edition: 2026-12-typical
        # engine: 0.4.9, format 1
        # options: X86_64 2026-12-typical
        t.0#3 -> t.1    # bob (begin) goes before ann (read Seats@t#1.sold at SeatsTest$Seats.book:18)
        """)
```

You may also see a line that begins `determino: ran under 2026-12-typical`. It names the kind of machine that was modelled: x86-64 unless you ask for another, also when your own computer is an ARM one, so that a test gives the same result everywhere. You can leave it for now.

## 4. Read the failure

From the top:

- **How it was found.** _determino_ ran the test once in the usual order, in which each thread runs until it ends or has to wait. That run passed. Then it tried random orders, and one failed.
- **`THREW`.** What went wrong, as JUnit would say it: two tickets, not one.
- **The schedule.** Everything needed to make that run again. Lines that start with `#` are its settings. Each other line is a place where the run left the usual order, and here there is only one:

  ```text
  t.0#3 -> t.1    # bob (begin) goes before ann (read Seats@t#1.sold at SeatsTest$Seats.book:18)
  ```

  The left side is for _determino_. The right side is for you: just before Ann's thread did what is on line 18, Bob's thread began.

Line 18 is `sold.put(seat, name)`, and the first thing that it does is to read the field `sold`, which is why the line says "read". `Seats@t#1` is the `Seats` object. So Ann had already asked whether the seat was sold, and was told no. Then Bob asked, and was told no as well. Each call to the map is safe. The gap between two calls is not.

## 5. Make it happen again

Copy the annotation from the message over the one in the test:

<!-- fragment: the annotation, as the message above prints it -->
```java
    @DeterminoTest(replay = """
        determino schedule 1
        # edition: 2026-12-typical
        # engine: 0.4.9, format 1
        # options: X86_64 2026-12-typical
        t.0#3 -> t.1    # bob (begin) goes before ann (read Seats@t#1.sold at SeatsTest$Seats.book:18)
        """)
```

Run it again. This time there is no search, only the one run, and it fails in the same way:

```text
Replayed the schedule given in replay, and found 1 failing outcome.
Options: X86_64 2026-12-typical

THREW: main: org.opentest4j.AssertionFailedError: expected: <1> but was: <2>
```

The annotation is printed again below that. It will do so every time you run it. You can add a print statement or a breakpoint and look around. If you change the code so much that the schedule no longer fits, the run ends `DIVERGED` and says where.

## 6. Fix it

Ask and sell in one call. Change `book` to:

<!-- fragment: the method of the example above, fixed -->
```java
        boolean book(String seat, String name) {
            return sold.putIfAbsent(seat, name) == null;
        }
```

Now have _determino_ search in order, not at random, and run the test:

<!-- fragment: the annotation of the example above -->
```java
    @DeterminoTest(explore = 2)
```

It passes. What does that tell you?

- **`@DeterminoTest`** on its own tries the usual order and then a batch of random ones. A pass means that none of those failed. It is quick and finds many bugs, but it proves nothing.
- **`@DeterminoTest(explore = 2)`** tries every order that leaves the usual one in at most two places. A pass means that none of them fails. The old bug needed one such place, so this search would have found it, and it finds nothing now.

Neither replaces the other. A bug that needs three such places passes `explore = 2`, and random orders may still find it: a missing `volatile` is often like that. So keep a test with the plain annotation as well. And neither says anything about code that the test doesn't run.

## 7. Test your own code

Pick a small class that threads share, and write the same kind of test. With a thread pool it looks like this:

<!-- snippet: determino-junit/src/test/java/examples/junit/PoolCounterTest.java#pool -->
```java
@DeterminoTest
void everyVisitIsCounted() {
    AtomicInteger visits = new AtomicInteger();
    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
        pool.submit(visits::incrementAndGet);
        pool.submit(visits::incrementAndGet);
    } // close() waits for both
    assertEquals(2, visits.get());
}
```

Four things help:

- **Wait for your threads.** `join` each one, or close the pool, before you assert. Otherwise the assertion runs while they are still working.
- **Assert what is true in every order.** "One ticket was sold", not "Ann got it".
- **Keep it small.** Two threads that each do one or two things are enough for many bugs. Each further step makes many more orders to try. A pool takes many steps of its own, so search one with `explore = 1`: for the test above that takes about a second, and `explore = 2` more than a minute.
- **Set up inside the test method.** `@BeforeEach` and the other lifecycle methods aren't supported.

Next, [Test your code](guide.md) has the rest: timeouts, files, networks, several processes, and what to do when a run ends in a way you didn't expect.
