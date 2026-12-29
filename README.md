# Probes

Small programs that ask a real JVM, processor or operating system what it does, and the scripts that run them on GitHub's machines. This branch stands apart from `main` and is never merged.

| Folder | Asks | Run it here | On GitHub |
|---|---|---|---|
| `probes/` | what a Java program sees: outcomes of racing threads, waits, file names, sockets | `java Run.java`, or `java Run.java Outcomes` | the machines and JDKs in `run.txt` |
| `code/` | which machine code the JVM's compilers make of short methods | `tools/listings.sh hotspot $JAVA_HOME x86-64 out` | the JDKs and processors in `listings.txt`, other processors under qemu |
| `racy/` | which results generated racing two-thread programs print on a real JVM, to hold against determino's model | `racy/run.sh 21 300000` | not run there; `racy/seen/` has what was printed |
| `linux/` | what Linux does with files, a power failure, pipes and TCP, and which thread it runs | `linux/run.sh` (root, about 6 minutes) | Linux on x86-64 and ARM |

A push to this branch runs the folder it changes, and of `probes/` only the programs that it changes, if any. Each job uploads what was printed, together with what the machine and the JVM are, also after a failure.

**A Java probe** says in its first line how to run it: `// flags: -Xint; seconds: 30`, and where it takes arguments, one run for each set: `; arguments: int | long`. Its doc comment says what it asks. One in `code/` takes the number of rounds and calls each method that often.

**`probes/memory/Outcomes.java`** holds most questions about memory: each is a few lines in a nested class. A new one goes there.

**What a result says.** What was seen happens. What wasn't seen may happen all the same: these machines are virtual, small and shared, and a count belongs to its machine and run. A listing shows how one build compiled a method once; under qemu it says nothing about how a real processor orders the instructions.
