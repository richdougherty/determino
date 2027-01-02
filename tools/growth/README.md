# What grows in a long run

A run of days must not take more of the host's memory the longer it goes, unless the program itself keeps more.

`state_growth.py` runs a guest for many steps and counts what every list, map and byte string of `World.state` holds,
several times. A place whose count rose every time is printed as `GROWS`, and the tool fails.

```sh
python3 tools/growth/state_growth.py --steps 20000000 --counts 6 GoesOnWide direct
```

`tests/guests/GoesOnWide.java` does one kind of thing again and again, by its argument: `throws`, `files`, `channels`,
`datagrams`, `virtual`, `timers`, `direct`, `classes`, `locks`, `text`, `prints`. Each part leaves nothing behind in
the program itself, so what grows is the emulator's. `GoesOn` is the plain one.

Known to grow, and meant to: the console and the output of a process (`prints`), and what a script asked to be kept.
Known to grow, and open: the classes of class loaders that were unloaded (`classes`), and ports that rest after a
connection (`channels` ends when none is left).

Run it before a release with each part; it needs the Python library built from the same tree.

## What costs more the more there is

`instructions.py` runs a guest with N, 2N and 4N of something under valgrind's callgrind and compares the host's
instructions: twice the work should take about twice as many.

```sh
python3 tools/growth/instructions.py WakesMany 500
```

`WakesMany N` keeps the Thread objects of N ended threads, then has threads wait, be woken and listed.
