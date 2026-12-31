# Export a schedule to a real JVM

```text
python3 examples/export-schedule/run.py out
```

[run.py](run.py) steers four small programs to their bugs in determino, and writes each thread order as Java that reproduces the bug without determino to a folder in `out`: with breakpoints, and with latches where they can create the order. The programs are in [java/shop](java/shop).

[The guide](../../docs/guides/export-schedule.md) explains the steps of a schedule, how to run the files, and what can't be exported.
