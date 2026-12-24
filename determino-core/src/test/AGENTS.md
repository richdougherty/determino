# Agents: tests in determino-core

## What a test shows

| Claim | What shows it | What doesn't |
|---|---|---|
| **It can happen** | One run that gives it: a `Script`, or a recorded schedule | A search that might come to it |
| **The model never gives it** | A search with no bound that ended with nothing cut off, on a program small enough; or enumeration (`Axioms`) | A bounded or random search, however long |
| **Not found within bound N** | A search of every run within N that ended, **and** a control: the same search, no deeper, finds it once the rule that forbids it is taken out | The search alone. It may be too shallow to find anything |

- Take a rule out with `determino.internal.brokenMapping` (`BrokenMappingTest`), or take the barrier out of the program (`SB` beside
  `SB_volatile`). Coherence and dependencies have no switch: use a model that lacks them, such as `incoherentPlainReads()`.
- Test the **model** with scripts, small programs and controls. Test the **search** apart from it, where every answer is known: programs
  so small that all their schedules can be listed, and the search's own decisions looked at one by one (`-Pchecked`,
  `ReductionCampaign`).
- Random searches (PCT, SURW, POS) promise a chance, not coverage. Test the chance: count outcomes over many seeds of a small program,
  against what the algorithm promises.

## Prefer a known schedule to a search

A test that only needs to reach one outcome (a bug, a weak memory-model result) shouldn't search for it on every run.
Drive it with a `Script` or replay a recorded schedule (`RecordedSchedules`) instead:

- **Faster.** One run instead of thousands, so the suites stay quick enough to run often.
- **Deeper.** A script reaches outcomes past the search's bound; a missed outcome from a bounded search proves nothing
  about the model (JDK-8262877's test on POWER needs 5 departures).
- **Clearer.** A script says why the outcome happens.
- **Safe when stale.** A recording that no longer fits falls back to the search, so it costs time, never a wrong
  verdict.

When a machine or an axiom gives an outcome that a search doesn't find, don't search deeper first. Cut the program down
until a search ends, read the schedule it finds, and write that as a `Script` for the whole program (`SeenOnMachinesTest`:
one run, where 140,000 runs hadn't found it). A search that ends without the outcome, on the small program, is a gap.

Keep searching where the search is the point: outcomes that must never happen, and tests of the explorer itself.
Improve `Script` or the recording helper when they get in the way.

## Give a hang a step limit

A test that expects a run to hang (a lost wake-up, a hoisted spin, a leaked lock) should set a step limit near what
the program needs, not leave the default of 1,000,000: each hung run otherwise costs seconds, twice when it is replayed.
The same goes for a bounded search of a program that stalls: it makes about a run per step of the stall.
