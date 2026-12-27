# Speed-ups that aren't made

What costs too much is best controlled by the script or the test driver: with `settle`, with a less precise memory for
that run, or by leaving out steps that lead nowhere new. In a component:

- A simple speed-up, which plainly gives the same result, can just be made.
- For any other the plain component stays as it is, and a second, optimised variant goes beside it. The plain one is the
  one to trust, and the optimised one is checked against it.
- Either way, write down why every outcome is still there. A long run of random programs that finds no difference is a check,
  not that reason.

## In the components

- [ ] **POWER: a thread's own last store hides what came before it.** In `src/memory/power.rs`, each thread keeps every store that
  reached it, by place, until a barrier lets older ones go. A thread that stores to one place many times (a counter, an
  index) without a barrier gets a long list, and each load looks through it. The idea: when a thread's own store comes,
  take out the older entries for the same bytes, since its later loads can't see behind it.
  - Cost today: guest `Carried` takes about 2.4 s on `power` and 0.5 s on `arm`.
  - To show first: that nothing else looks at those entries. Loads that were put off before the store do. So may the check
    that loads of one place don't go backwards, a compare-and-swap's choice of the store that it read, and what a thread
    notes for whoever waits for it.
  - Without it: `settle 0` at times that the script chooses.

## In the drivers

- [ ] **POWER: leave out steps that lead nowhere new** when a driver goes through all orders. The test of `Shapes` in
  `tests/worlds.rs` is where these are tried:
  - what comes to a thread that reads no more waits until somebody needs all to have it;
  - a store goes to its own thread alone, and isn't also offered as one that all have at once, or as one put off.

## In the tests

- [ ] **Started machines are kept until the program ends** (`STARTS` in `src/drive.rs`), one for each JDK, memory and set of
  options, so that a second test like it starts at once. In a full run of `tests/worlds.rs` some 1.8 GB stay for these and
  the JDKs' images; the peak was 5 GB, when several tests with many worlds ran beside each other. Worlds themselves are
  given back when a test ends. If it grows too much: keep only the last few started machines.
