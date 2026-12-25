# Probes

Small Java programs, run on GitHub's machines to see what a real JVM and system do there. This branch stands apart from `main` and is never merged.

- `run.txt` names the machines and JDKs, one pair a line. A push runs every program in `probes/` on each of them.
- A program says what it needs in its first line: `// flags: -Xint; seconds: 30`. The flags are the JVM's.
- `java Run.java` does the same on the machine at hand, into `out/`: what each program printed, its exit code and time, and in
  `machine.txt` what the machine and the JVM are. Each GitHub job uploads that folder, also after a failure.

The machines are virtual, small and shared. What was seen there happens; what wasn't seen there may happen all the same. Times and rates are worth little without the machine beside them.
