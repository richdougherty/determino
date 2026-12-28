# Debug by hand

The debugger is in the manner of jdb and gdb, for the program and the whole machine under it. It is the quickest way to find the moment that a test should go to.

```sh
python3 -m determino classes Till
```

`Till` is the program of the [tutorial](../tutorial.md). With these commands it comes to the same place:

```commands
begin Ann
until Till.pay:6
locals
hold Ann
go
print Till.balance
back
print Till.balance
```

Its answers, after each command:

| Command | |
|---|---|
| `begin Ann` | all go on until a thread of that name begins, which is then the current one |
| `until Till.pay:6` | she goes on alone to that line |
| `locals` | `amount = 80` |
| `hold Ann` | she stands still from now on |
| `go` | the others go on until nothing more can happen |
| `print Till.balance` | `20` |
| `back` | the last command is undone |
| `print Till.balance` | `100` |

## Commands to know

| | |
|---|---|
| `threads`, `where`, `list` | all threads; the calls of this one; the source |
| `print a.next[3]` | a local, a static field, and on from there |
| `step`, `line`, `into` | one step; a line over calls; a line into them |
| `break POINT`, `go` | as in any debugger |
| `profile` | as `go`, and then which methods took the steps |
| `can`, `do STEP` | each thing that can happen next, and one of them: a store that arrives, a packet, the disk |
| `look memory` | a part of the machine: `clock`, `threads`, `memory`, `locks`, `jvm`, `gone`, `disk`, `console`, `net` |
| `back`, `keep NAME`, `restore NAME` | there and back |
| `record FILE` | writes down the commands that led here |

`help` has them all, and the empty line does the last one again. Points are written [as in a script](../reference/points-and-steps.md#points).

## From there to a test

`record FILE` keeps the way to an interesting place, and `python3 -m determino classes Till --commands FILE` goes there again. For a [test](tests.md), the same words go into Python: `until Till.pay:6` is `ann.until("Till.pay:6")`.
