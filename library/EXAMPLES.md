# Things to do with a run

The names may still change. Each of these is used in the library's own tests (`src/test/java/nz/rd/determino`).

1. Run a piece of the test, in the test.

       Run run = Determino.run(() -> {
           List<String> list = new ArrayList<>();       // made inside: a lambda may use numbers and Strings from around it, no other objects
           list.add("a");
           return list.size();
       });
       assertEquals("1", run.outcome());

2. Every outcome within a bound, and how far the search went.

       Search s = Determino.search(CounterTest::twoAdds, 20_000);
       assertEquals(Set.of("1", "2"), s.outcomes());
       assertTrue(s.finished());                    // nothing left that it would try; toString() says what it skipped

3. Something always holds, or can happen.

       s.assertAlways(o -> !o.equals("0"));         // count is volatile: with a plain field "always" isn't said, as a real JVM may do more
       s.assertSometimes("1");

4. The same program on another processor.

       Determino.on(Platform.hotspot(AARCH64, C2)).search(PublishTest::unsafe, 20_000).assertSometimes("seen empty");

5. The power fails at any point.

       Determino.on(platform).with("crash").search(FileTest::save, 20_000);

6. The run that gave an outcome, again.

       Run lost = s.run("1");
       assertEquals("1", lost.again().outcome());

7. Look at the world at a step.

       Moment m = lost.at(120);
       m.world().threads().forEach(System.out::println);
       m.world().field(CounterTest.class, "count");
       lost.told();                                // each step: who, what, and the source line

8. The other way from there.

       lost.at(120).choices();
       lost.at(120).fork(1).outcome();

9. A rule for every moment of every run.

       Determino.search(LockTest::twoInside, 20_000).everywhere(LockTest::atMostOneInside);

10. Keep a run in a file, and look at it from the command line. The script is `library/determino`.

        lost.save(Path.of("lost.run"));             // or lost.line(), to paste into a test
        determino show lost.run@120 -cp target/test-classes
        determino fork lost.run@120 1 -cp target/test-classes
        Determino.again(CounterTest::twoAdds, Files.readString(Path.of("lost.run")));

Steer a run by names and lines, with no search.

        Run lost = Determino.run(TillTest::twoPay, "Ann to TillTest.java:15", "Bob to end", "Ann to end");
        determino run TillTest#twoPay --script "Ann to TillTest.java:15; Bob to end; Ann to end"

A place in the code may have a name, which stays when the lines move; to a run it is nothing at all.

        if (balance >= amount) {
            Determino.mark("checked");
            balance -= amount;
        }

        Determino.run(TillTest::twoPay, "Ann to checked", "Bob to checked", "Ann to end");
        Determino.run(TillTest::twoPay, "Ann to the write of Till.balance", "Bob to Till.pay");
        run.at("checked").world();

What memory holds at a moment, and when it changed. A path goes from a static field through objects and arrays.

        run.at(7).world().field(Till.class, "till.balance");
        run.at(7).world().holder(Till.class, "till");
        run.changes(Till.class, "queue.items[0].name").forEach(System.out::println);

How a run ended is a value of its own, not read off the outcome's words.

        search.assertNever(Ending.STUCK);

A failed assertion tells the run, and then where the nearest run that goes right parts from it; `run.nearest(r -> ...)` gives both.

What if memory had held something else at that moment? The run goes on from there with it; it can be kept and made again like any other.

        run.at(8).put(Till.class, "till.balance", 50).fork("Bob to end");

The same from the command line:

        determino show till.run Till.balance
        determino show till.run@8 Till.balance
        determino fork till.run@8 --script "Bob to end" --put Till.balance=50

What happened, and how things stood, as text for a file: one fact a line, so an ordinary diff compares two. Ann's third step is "Ann 3" in every order.

        run.trace();
        run.at(run.step("Ann 3")).snapshot().text();
        run.at(9).snapshot().since(run.at(8).snapshot());   // [Till.balance: 100 -> 70]

        determino trace till.run > a.trace
        determino snapshot "till.run@Ann 3"
        determino snapshot till.run@8 end
