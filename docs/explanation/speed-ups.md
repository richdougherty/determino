# Speed-ups that aren't made

Control high costs in the script or the test driver: use `settle`, use a less precise memory for that run, or skip steps that lead nowhere new. In a component:

- Make a simple speed-up directly if it plainly gives the same result.
- For any other speed-up, keep the plain component as it is, and place a second, optimised variant beside it. Trust the plain component, and check the optimised one against it.
- Either way, write down why every outcome remains possible. A long run of random programs that finds no difference is a check, not that reason.

## In the components

- [ ] **POWER: a thread's own last store hides what came before it.** In `crates/memory/src/power.rs`, each thread keeps every store that reached it, by place, until a barrier lets older ones go. A thread that stores to one place many times (a counter, an index) without a barrier builds a long list, and each load searches through it. The idea: when a thread's own store arrives, remove older entries for the same bytes, because its later loads cannot see behind it.
  - Cost today: guest `Carried` takes about 2.4 s on `power` and 0.5 s on `arm`.
  - Show first that nothing else looks at those entries. Loads that were put off before the store do look at them. The check that loads of one place do not go backwards, a compare-and-swap's choice of the store it read, and what a thread notes for whoever waits for it may also look at them.
  - Without it: `settle 0` at times that the script chooses.

## In the drivers

- [ ] **POWER: leave out steps that lead nowhere new** when a driver goes through all orders. The `Shapes` test in `tests/worlds/orders.rs` is where these are tried:
  - what comes to a thread that reads no more waits until somebody needs all to have it;
  - a store goes to its own thread alone, and is not also offered as one that all have at once, or as one put off.

## In the tests

- [ ] **Started machines are kept until the program ends** (`STARTS` in `src/drive/setup.rs`), one for each JDK, memory, and set of options, so a second matching test starts immediately. In a full run of `tests/worlds/`, about 1.8 GB remains for these and the JDKs' images. The peak was 5 GB when several tests with many worlds ran beside each other. Worlds themselves are released when a test ends. If this grows too much: keep only the last few started machines.
