# Racing programs on real JVMs

Generated two-thread programs with data races, run many times on a real JVM, to see which results it prints. They are
held against the results that determino's model of the compiler and of x86 memory gives for the same programs: every
result a real JVM printed has to be among the model's.

- `21/Racy.java`, `31/Racy.java`: 60 programs each (`P0` to `P59`), written by determino's
  `scripts/raceless_programs.py` in its `racy` mode. Each program is a class with two methods, `a()` and `b()`, one for
  each thread. `Shapes.java` is the class they extend.
- `Real.java` runs them: two threads that stay, one fresh object per round, one of the two starting a little later in
  turn. It prints a line for each result of each program, `P3 0,1 110000 12345`: the program, what the threads returned,
  the fields at the end, and how often.
- `run.sh SEED ROUNDS [JVM OPTIONS...]` compiles and runs them on the JVM of `JAVA_HOME`.
- `seen/`: what was printed on x86-64 with 4 processors, by HotSpot 17, 21 and 25, HotSpot 21 with only C1 and with only
  C2, and OpenJ9 21 (seed 21: 300,000 rounds; seed 31: 3,000,000). The first lines of each file say which JVM and options.

    JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 racy/run.sh 21 300000 -XX:-TieredCompilation

What was seen happens. What wasn't seen may happen all the same: the machine was virtual, small and shared.
