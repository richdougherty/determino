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
Known to grow, and open: the classes of class loaders that were unloaded (`classes`).

Run it before a release with each part; it needs the Python library built from the same tree.

## What costs more the more there is

`instructions.py` runs a guest with N, 2N and 4N of something under valgrind's callgrind and compares the host's
instructions: twice the work should take about twice as many.

```sh
python3 tools/growth/instructions.py WakesMany 500
```

`WakesMany N` keeps the Thread objects of N ended threads, then has threads wait, be woken and listed.

## The numbers of a build

`report.py` runs both kinds with a fixed set of guests and writes the results to `growth.json`: for each guest that
goes on, the places that grew and the most memory the process had; for each counted guest, the instructions with N, 2N
and 4N, the instructions for each one more, and how much more twice the work cost.

```sh
python3 tools/growth/report.py --out growth.json --against last/growth.json --wasm js/pkg/determino_js_bg.wasm
```

Some places grow in a run of this length and are bounded: ports rest for a time after a connection, and the last
threads that ended stay until there are twice as many. So a growing place alone doesn't fail the report.

With `--against` the file of the release before, it fails where this build is worse: a place grows that didn't, one
more of something costs over 5 % more instructions, or the WebAssembly module is over 5 % larger. Instruction counts
are the same from run to run on one machine, and differ a little between machines and versions of Python; compare
files made on the same one. It takes about ten minutes on four cores. The file goes with a release.

## What the WebAssembly module's bytes are for

`wasm_parts.py` sums twiggy's list of a module built with its names, by crate, by module or type, and by subject
(words in the names). Its head says how to make the list.
