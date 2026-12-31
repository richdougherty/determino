# Examples

All need the Python library (see [python/README.md](../python/README.md)) and a JDK 21 or 25 in `JAVA_HOME`. The tests of this repository run all but the clusters.

- [concurrency](concurrency): some fifty well-known faults in small programs, each beside a correct variant. [cases.py](concurrency/cases.py) has a short script for each that goes straight to the fault. `python3 examples/concurrency/run.py` runs all of them, and `python3 examples/concurrency/run.py Stack` those with `Stack` in their names.
- [jdk-faults](jdk-faults): faults in the JDK's own `java.util.concurrent`, each with its program, script and output. `python3 examples/jdk-faults/map-size-wrong/run.py` runs one.
- [export-schedule](export-schedule): writes a thread order found in determino as a JUnit test with latches, or as one Java file that steers the unchanged program with breakpoints, to reproduce a bug on a real JVM. `python3 examples/export-schedule/run.py out` writes both for three small programs.
- [clusters](clusters): ZooKeeper and Kafka on several machines, with power cuts and a divided network. `run.py` needs Maven and network access to fetch them.
